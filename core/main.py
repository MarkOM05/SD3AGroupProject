from listing_agent import run_listing_agent
import json
import os
from typing import Literal, Optional
print("test")

from fastapi import BackgroundTasks, FastAPI, Header, HTTPException, Response, Request
from fastapi.middleware.cors import CORSMiddleware
from google.cloud.firestore_v1.base_query import FieldFilter
from pydantic import BaseModel, Field

import chain
import store
from listing_fetch import fetch_listing_text, is_supported_link
from store import SERVER_TIMESTAMP, db, require_role
from affordibility import (
    DEFAULT_INTEREST_RATE,
    MAX_LTV,
    MAX_REPAYMENT_SHARE,
    check_affordability,
    estimate_net_monthly_income,
    monthly_repayment,
)
from affordibility_agent import run_affordability_agent
from underwriting_agent import run_committee
from valuation import predict_price
import stripe

from models import (
    AffordabilityIn,
    ApprovalIn,
    ApplicationForm,
    PropertySpec,
    Status,
    CheckoutRequest,
    ParseRequest
)

from audit_pack import audit_pack_csv, audit_pack_pdf, audit_pack_rows

stripe.api_key = os.environ["STRIPE_PRIVATE_KEY"]

app = FastAPI(title="AL Core API")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["https://alagenticlender.onrender.com"],
    allow_methods=["*"],
    allow_headers=["*"],
)

# Payment prices
PRICES = {
    "fast_track_appraisal": 4900,
}


@app.get("/health")
def health():
    return {"status": "ok"}


def deliberate_application(application_id, form):
    ref = db.collection("applications").document(application_id)
    ref.update({"status": "Under Review"})
    print(f"[{application_id}] deliberation started", flush=True)
    try:
        memo = run_committee(application_id, form)
        ref.update({"status": "AI Deliberated", "agentDecision": memo["decision"]})
    except Exception as error:
        # background errors dont reach the app so record them on the application
        import traceback
        print(f"[{application_id}] deliberation failed: {error!r}", flush=True)
        traceback.print_exc()
        ref.update({"status": "Needs Manual Review", "agentError": repr(error)})


# ---------- applications ----------

def payment_id(application_id, purpose):
    # one payment per application and purpose so the other endpoints can find it again
    return f"{application_id}_{purpose}"


@app.post("/applications", status_code=201)
def create_application(form: ApplicationForm, background_tasks: BackgroundTasks,
                       authorization: Optional[str] = Header(None)):
    borrower_id = require_role(authorization, "borrower")

    try:
        broker_id = store.get_or_assign_broker(borrower_id)
    except store.NoBrokersAvailable:
        raise HTTPException(status_code=503, detail="No brokers available")

    data = form.model_dump()
    app_ref = db.collection("applications").document()  # makes the id before saving
    user_ref = db.collection("users").document(borrower_id)
    purpose = "fast_track_appraisal"
    pay_ref = db.collection("payments").document(payment_id(app_ref.id, purpose))

    # save the application and its pending payment together
    batch = db.batch()
    batch.set(app_ref, {
        **data,
        "borrowerId": borrower_id,
        "assignedBrokerId": broker_id,
        "status": "Submitted",
        "createdAt": SERVER_TIMESTAMP,
    })
    batch.set(pay_ref, {
        "amount": PRICES[purpose],
        "currency": "eur",
        "provider": "stripe",
        "purpose": purpose,
        "applicationId": app_ref.id,
        "userId": borrower_id,
        "status": "pending",
        "createdAt": SERVER_TIMESTAMP,
    })
    batch.set(user_ref, {
        "assignedBrokerId": broker_id,
        "updatedAt": SERVER_TIMESTAMP,
    }, merge=True)
    batch.commit()

    background_tasks.add_task(deliberate_application, app_ref.id, data)
    return {"applicationId": app_ref.id, "paymentId": pay_ref.id}


@app.post("/valuation")
def valuation(body: PropertySpec, authorization: Optional[str] = Header(None)):
    try:
        estimate = predict_price(
            county=body.county,
            sizeSqm=body.sizeSqm,
            bedrooms=body.bedrooms,
            type=body.type,
            berRating=body.berRating,
        )
    except FileNotFoundError:
        # the joblib files arent on the server yet
        raise HTTPException(status_code=503, detail="Valuation model not available")
    except Exception as error:
        print(f"valuation failed: {error!r}", flush=True)
        raise HTTPException(status_code=500, detail="Valuation failed")

    return {"estimatedPrice": round(estimate)}


APPROVABLE = {"Applied", Status.submitted.value, Status.ai_deliberated.value}

@app.post("/applications/{app_id}/approve")
def approve(app_id: str, body: ApprovalIn, authorization: Optional[str] = Header(None)):
    # Only a logged-in underwriter may approve
    underwriter_id = store.require_role(authorization, "underwriter")

    # Load the application and mark it "Approving" in one step,
    # so a double click can't mint two loan notes
    ref = store.db.collection("applications").document(app_id)
    application = store.claim(store.db.transaction(), ref, APPROVABLE, Status.approving.value)

    # The APR and credit memo come from the committee's saved results, not from the request
    #apr = application.get("aprPercent")
    apr = application.get("aprPercent")
    underwriter_reasoning = body.underwriterReasoning.strip()
    credit_memo = application.get("creditMemo")
    if not isinstance(apr, (int, float)) or not 0 <= apr <= 100 or not credit_memo:
        ref.update({"status": application["status"]})  # put the old status back
        raise HTTPException(status_code=409, detail="Application has no valid APR or credit memo yet")

    # The audit record: everything this decision was based on
    audit_record = {
        "applicationId": app_id,
        "borrowerId": application["borrowerId"],
        "underwriterId": underwriter_id,
        "loanType": "Mortgage",
        "income": application["income"],
        "debts": application["debts"],
        "deposit": application["deposit"],
        "valuation": application.get("mlValuation"),
        "property": "house",
        "principal": application["propertyValue"] - application["deposit"],
        "termMonths": application["termYears"] * 12,
        "aprPercent": apr,
        "creditMemo": credit_memo,
        "underwriterReasoning": underwriter_reasoning,
    }
    audit_json = json.dumps(audit_record, sort_keys=True)

    # Write to the blockchain
    try:
        result = chain.approve_loan(audit_json)
    except Exception as error:
        ref.update({"status": application["status"]})  # put the old status back
        raise HTTPException(status_code=502, detail=f"Blockchain error: {error}")

    # Save the results, including the exact text we hashed (needed to verify later)
    ref.update({
        "status": Status.approved.value,
        "aprBps": round(apr * 100),
        "auditRecord": audit_json,
        "underwriterReasoning": underwriter_reasoning,
        "approvedBy": underwriter_id,
        "updatedAt": store.SERVER_TIMESTAMP,
        **result,  # tokenId, auditHash, txHash, auditTxHash
    })
    return {"id": app_id, "status": Status.approved.value, **result}


@app.get("/applications/{app_id}/verify")
def verify(app_id: str):
    # Anyone can check that the saved audit record still matches the chain
    snapshot = store.db.collection("applications").document(app_id).get()
    if not snapshot.exists:
        raise HTTPException(status_code=404, detail="Application not found")
    application = snapshot.to_dict()
    if "auditRecord" not in application:
        raise HTTPException(status_code=409, detail="This application has no on-chain record yet")
    try:
        result = chain.verify(application["tokenId"], application["auditRecord"])
    except Exception as error:
        raise HTTPException(status_code=502, detail=f"Blockchain error: {error}")
    return {"id": app_id, **result}


# ---------- calculators / models ----------

@app.post("/affordability-estimate")
def affordability_estimate(body: AffordabilityIn):
    result = check_affordability(**body.model_dump())

    if result["decision"] == "PASS":
        return {"decision": "PASS"}

    failed = [r for r in result["reasons"] if r.startswith("FAIL")]
    return {"decision": "FAIL", "reasons": failed}

@app.post("/affordability")
def affordability(body: AffordabilityIn, authorization: Optional[str] = Header(None)):
    # the decision and figures come straight from the calculation, not the LLM
    result = check_affordability(income=body.income, debts=body.debts, deposit=body.deposit,
                                 propertyValue=body.propertyValue, termYears=body.termYears)

    try:
        explanation = run_affordability_agent(income=body.income, debts=body.debts,
                                              deposit=body.deposit,
                                              property_value=body.propertyValue,
                                              term_years=body.termYears)
    except Exception as e:
        # still return the calculation if the LLM call fails
        explanation = None
        result["explanation_error"] = str(e)

    return {**result, "explanation": explanation}

# ---------- Later sprints (not implemented yet) ----------

def in_range(value, low, high):
    return value if value is not None and low <= value <= high else None

COUNTIES = {
    "Carlow", "Cavan", "Clare", "Cork", "Donegal", "Dublin", "Galway", "Kerry", "Kildare",
    "Kilkenny", "Laois", "Leitrim", "Limerick", "Longford", "Louth", "Mayo", "Meath",
    "Monaghan", "Offaly", "Roscommon", "Sligo", "Tipperary", "Waterford", "Westmeath",
    "Wexford", "Wicklow",
}


def check_values(v):
    # anything that looks wrong is returned empty, never as a wrong value
    return {
        "asking_price": in_range(v["asking_price"], 10_000, 20_000_000),
        "floor_area_m2": in_range(v["floor_area_m2"], 10, 2_000),
        "bedrooms": in_range(v["bedrooms"], 1, 15),
        "county": v["county"] if v["county"] in COUNTIES else None,
        "property_type": v["property_type"],
        "ber": v["ber"],
    }

@app.post("/parseListing")
def parse_listing(body: ParseRequest, authorization: Optional[str] = Header(None)):
    #require_role(authorization, "borrower")

    # 1. check the link and get the listing text
    url = body.url.strip()
    if not is_supported_link(url):
        #raise HTTPException(status_code=400, detail="Link must be a Daft.ie, myhome.ie or eracork.ie listing")
        raise HTTPException(status_code=400, detail=f"TEST not supported: {url!r}")
    text = fetch_listing_text(url)

    # 2. the listing agent picks the values out of the text
    try:
        result = run_listing_agent(text)
    except Exception as error:
        print("listing agent failed:", error, flush=True)
        raise HTTPException(status_code=503, detail="Listing parser unavailable")
    values = check_values(result["values"])

    # 3. send the values back to the app (nothing is stored)
    missing = [name for name, value in values.items() if value is None]
    if len(missing) == len(values):
        raise HTTPException(status_code=404, detail="No property details found at that link")
    return {"values": values, "missing": missing}

# deliberation runs by itself on submission, this runs it again if there was a problem
RERUNNABLE = {"Applied", "Submitted", "AI Deliberated", "Needs Manual Review"}

@app.post("/applications/{app_id}/deliberate", status_code=202)
def deliberate(app_id: str, background_tasks: BackgroundTasks, force: bool = False,
               authorization: Optional[str] = Header(None)):
    # 1. only underwriters can run it again
    require_role(authorization, "underwriter")

    # 2. an application can get stuck on "Under Review" if the server restarts during a run,
    # force=true lets the underwriter run those again
    allowed = RERUNNABLE | {"Under Review"} if force else RERUNNABLE

    # 3. check the status and mark it "Under Review" in one step, so a double click cant start two runs
    ref = db.collection("applications").document(app_id)
    application = store.claim(db.transaction(), ref, allowed, "Under Review")
    ref.update({"agentError": None})  # clear the error from the last run

    # 4. the committee only gets what the borrower entered, same as on submission
    form = {name: application[name] for name in ApplicationForm.model_fields if name in application}

    # 5. run it in the background, the app sees the new status when its done
    background_tasks.add_task(deliberate_application, app_id, form)
    return {"id": app_id, "job": "started"}

# same as approve, plus the ones the committee couldnt finish
DECLINABLE = APPROVABLE | {"Needs Manual Review"}

@app.post("/applications/{app_id}/decline")
def decline(app_id: str, authorization: Optional[str] = Header(None)):
    # 1. only a logged-in underwriter may decline
    underwriter_id = require_role(authorization, "underwriter")

    # 2. check the status and mark it "Declined" in one step,
    # so it cant be approved and declined at the same time
    ref = db.collection("applications").document(app_id)
    store.claim(db.transaction(), ref, DECLINABLE, "Declined")

    # 3. save who declined it and when
    ref.update({"declinedBy": underwriter_id, "updatedAt": SERVER_TIMESTAMP})
    return {"id": app_id, "status": "Declined"}


@app.get("/applications/{app_id}/audit-pack")
def audit_pack(app_id: str, format: Literal["pdf", "csv"] = "pdf",
               authorization: Optional[str] = Header(None)):
    # 1. only underwriters can download audit packs
    require_role(authorization, "underwriter")

    # 2. the application must be approved, so it has an audit record on the chain
    snapshot = db.collection("applications").document(app_id).get()
    if not snapshot.exists:
        raise HTTPException(status_code=404, detail="Application not found")
    application = snapshot.to_dict()
    if "auditRecord" not in application:
        raise HTTPException(status_code=409, detail="This application has no on-chain record yet")

    # 3. check the saved record still matches the chain, the pack is still made if the chain is down
    try:
        verification = chain.verify(application["tokenId"], application["auditRecord"])
    except Exception as error:
        verification = {"error": f"Could not reach the blockchain: {error}"}

    # 4. build the file and send it as a download
    rows = audit_pack_rows(app_id, application, verification)
    if format == "csv":
        content, media_type = audit_pack_csv(rows), "text/csv"
    else:
        content, media_type = audit_pack_pdf(app_id, rows), "application/pdf"

    return Response(
        content=content,
        media_type=media_type,
        headers={"Content-Disposition": f'attachment; filename="audit-pack-{app_id}.{format}"'},
    )


# ---------- stress test (use case 24) ----------
# What happens to the active applications if interest rates rise and house prices fall?
# No LLM is used, so the same scenario gives the same results every time.

# applications still waiting on a decision
ACTIVE_STATUSES = ["Applied", "Submitted", "Under Review", "AI Deliberated",
                   "Needs Manual Review", "Approving"]

NEEDED_FIGURES = ["income", "debts", "deposit", "propertyValue", "termYears", "mlValuation"]


class StressTestRequest(BaseModel):
    rateShockBps: int = Field(ge=100, le=300)               # 100 bps = 1 percentage point
    priceDropPercent: float = Field(default=0, ge=0, lt=100)


def has_all_figures(application):
    # every figure must be a number, and the ones we divide by must be above zero
    for name in NEEDED_FIGURES:
        if not isinstance(application.get(name), (int, float)):
            return False
    if application["deposit"] > application["propertyValue"]:
        return False
    return application["income"] > 0 and application["termYears"] > 0 and application["mlValuation"] > 0


def loan_figures(application, interest_rate, valuation):
    # work out the repayment, DTI and LTV for one application
    loan = application["propertyValue"] - application["deposit"]
    repayment = monthly_repayment(loan, interest_rate, application["termYears"])
    net_income = estimate_net_monthly_income(application["income"])

    # DTI = share of monthly take-home pay that goes on the mortgage and debts
    dti = round((repayment + application["debts"]) / net_income * 100, 2)
    # LTV = loan as a share of what the property is worth
    ltv = round(loan / valuation * 100, 2)

    return {
        "repayment": round(repayment, 2),
        "dti": dti,
        "ltv": ltv,
        "failsDti": dti > MAX_REPAYMENT_SHARE * 100,
        "failsLtv": ltv > MAX_LTV * 100,
    }


def dti_band(dti):
    # which bar of the chart an application belongs in
    if dti <= 20:
        return "<20%"
    if dti <= 30:
        return "20-30%"
    if dti <= 35:
        return "30-35%"
    if dti <= 40:
        return "35-40%"
    return ">40%"


def portfolio_summary(figures):
    # add up the figures of all applications for the cards and the chart
    failing_dti = 0
    failing_ltv = 0
    total_dti = 0
    bands = {"<20%": 0, "20-30%": 0, "30-35%": 0, "35-40%": 0, ">40%": 0}

    for f in figures:
        total_dti += f["dti"]
        bands[dti_band(f["dti"])] += 1
        if f["failsDti"]:
            failing_dti += 1
        if f["failsLtv"]:
            failing_ltv += 1

    return {
        "failingAffordability": failing_dti,
        "ltvOverCap": failing_ltv,
        "averageDti": round(total_dti / len(figures), 2) if figures else None,
        "dtiBands": bands,
    }


def result_label(figures):
    if figures["failsDti"] and figures["failsLtv"]:
        return "Fails both"
    if figures["failsDti"]:
        return "Fails DTI"
    if figures["failsLtv"]:
        return "LTV over cap"
    return "Pass"


@app.post("/stress-test")
def stress_test(body: StressTestRequest, authorization: Optional[str] = Header(None)):
    # 1. only underwriters can run it
    require_role(authorization, "underwriter")

    # 2. work out the new interest rate, e.g. 3.8% + 200 bps = 5.8%
    # (this replaces the 2 point buffer in the affordability check, it isnt added on top)
    new_rate = DEFAULT_INTEREST_RATE + body.rateShockBps / 100

    # 3. get the active applications
    applications = db.collection("applications").where(
        filter=FieldFilter("status", "in", ACTIVE_STATUSES)).stream()

    # 4. work out each application before and after the shock
    before_list = []
    after_list = []
    failing = []
    excluded = []

    for doc in applications:
        application = doc.to_dict()
        if not has_all_figures(application):
            excluded.append(doc.id)
            continue

        valuation = application["mlValuation"]
        new_valuation = valuation * (1 - body.priceDropPercent / 100)

        before = loan_figures(application, DEFAULT_INTEREST_RATE, valuation)
        after = loan_figures(application, new_rate, new_valuation)
        before_list.append(before)
        after_list.append(after)

        result = result_label(after)
        if result != "Pass":
            failing.append({
                "applicationId": doc.id,
                "borrowerId": application.get("borrowerId"),
                "before": before,
                "after": after,
                "result": result,
            })

    # 5. send the results back to the web app (nothing is stored)
    return {
        "scenario": body.model_dump(),
        "activeApplications": len(before_list) + len(excluded),
        "testedApplications": len(before_list),
        "before": portfolio_summary(before_list),
        "after": portfolio_summary(after_list),
        "failing": failing,
        "excluded": excluded,
    }


@app.post("/payments/create-intent")
def create_payment_intent(body: CheckoutRequest, authorization: Optional[str] = Header(None)):
    uid = require_role(authorization, "borrower")  # use whichever role pays

    amount = PRICES.get(body.purpose)
    if amount is None:
        raise HTTPException(400, "Unknown purpose")

    app_doc = db.collection("applications").document(body.applicationId).get()
    if not app_doc.exists or app_doc.get("borrowerId") != uid:
        raise HTTPException(403, "Not your application")

    intent = stripe.PaymentIntent.create(
        amount=amount,
        currency="eur",
        automatic_payment_methods={"enabled": True},
        metadata={
            "userId": uid,
            "applicationId": body.applicationId,
            "purpose": body.purpose,
        },
    )

    # attach the stripe intent to the pending payment made with the application
    db.collection("payments").document(payment_id(body.applicationId, body.purpose)).set({
        "amount": amount,
        "currency": "eur",
        "provider": "stripe",
        "purpose": body.purpose,
        "applicationId": body.applicationId,
        "borrowerId": uid,
        "status": "pending",
        "stripePaymentIntentId": intent.id,
        "updatedAt": store.SERVER_TIMESTAMP,
    }, merge=True)

    return {"clientSecret": intent.client_secret}


def update_payment(intent: dict, status: str):
    meta = intent["metadata"]
    ref = db.collection("payments").document(payment_id(meta["applicationId"], meta["purpose"]))
    ref.set({"status": status, "updatedAt": store.SERVER_TIMESTAMP}, merge=True)

    if status == "succeeded" and meta.get("purpose") == "fast_track_appraisal":
        db.collection("applications").document(meta["applicationId"]).set(
            {"fastTrack": True}, merge=True
        )


@app.post("/payments/webhook")
async def stripe_webhook(request: Request):
    payload = await request.body()
    try:
        event = stripe.Webhook.construct_event(
            payload, request.headers.get("stripe-signature"), os.environ["WEBHOOK_KEY"]
        )
    except (ValueError, stripe.SignatureVerificationError):
        raise HTTPException(400, "Invalid webhook")

    intent = event["data"]["object"]
    if event["type"] == "payment_intent.succeeded":
        update_payment(intent, "succeeded")
    elif event["type"] == "payment_intent.payment_failed":
        update_payment(intent, "failed")

    return {"received": True}

SUPPORT_RESPONSES = {
    "account": (
        "Thanks, we've received your ticket. For account issues, check that your "
        "email is verified and try signing out and back in. If the problem continues, "
        "our team will be in touch within 1-2 working days."
    ),
    "application": (
        "Thanks, we've received your ticket. You can check your application status "
        "under My Application. Your broker has been notified and will reply "
        "within 1-2 working days."
    ),
    "payments": (
        "Thanks, we've received your ticket. Declined payments are not charged. "
        "If money has left your account it will be returned in 3-5 days."
    ),
}


@app.get("/getSupportResponse")
def get_support_response(category: Literal["account", "application", "payments"],
                         authorization: Optional[str] = Header(None)):
    # 1. only a logged-in borrower can get a support reply
    require_role(authorization, "borrower")

    # 2. send back the reply for the category (an unknown category is rejected by FastAPI with 422)
    return {"category": category, "reply": SUPPORT_RESPONSES[category]}