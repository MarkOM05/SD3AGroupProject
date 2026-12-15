from listing_agent import run_listing_agent
import json
import os
from typing import Literal, Optional

from fastapi import BackgroundTasks, FastAPI, Header, HTTPException, Response, Request
from fastapi.middleware.cors import CORSMiddleware

import chain
import store
from listing_fetch import fetch_listing_text, is_supported_link
from store import SERVER_TIMESTAMP, db, require_role
from affordibility import check_affordability
from affordibility_agent import run_affordability_agent
from underwriting_agent import run_committee
from valuation import predict_price
import stripe

from models import (
    AffordabilityIn,
    ApplicationForm,
    PropertySpec,
    Status,
    StressTestCreate,
    ApprovalIn,
    CheckoutRequest,
    ParseRequest
)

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
        "aprPercent": body.aprPercent,
        "creditMemo": body.creditMemo,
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
        "aprBps": round(body.aprPercent * 100),
        "creditMemo": body.creditMemo,
        "auditRecord": audit_json,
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

@app.post("/applications/{app_id}/deliberate", status_code=202)
def deliberate(app_id: str, background: BackgroundTasks):
    # TODO: background.add_task(run_committee, app_id)
    return {"id": app_id, "job": "started"}

@app.post("/applications/{app_id}/decline")
def decline(app_id: str):
    raise HTTPException(status_code=501, detail="Not implemented in Sprint 1")


@app.get("/applications/{app_id}/audit-pack")
def audit_pack(app_id: str, format: Literal["pdf", "csv"] = "pdf"):
    raise HTTPException(status_code=501, detail="Not implemented in Sprint 1")


@app.post("/stress-test")
def stress_test(body: StressTestCreate):
    raise HTTPException(status_code=501, detail="Not implemented in Sprint 1")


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