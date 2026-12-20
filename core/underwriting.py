#takes other agents results and decides approve or decline or refer with a confidence level
import json
import os


# makes the final decision from the affordability and valuation results
# market is None when the ecb rates couldnt be reached
def make_decision(affordability, valuation, market=None):
    reasons = []

    # cant afford it so decline no matter what the property is worth
    if affordability["decision"] == "FAIL":
        decision, confidence = "DECLINE", "HIGH"
        reasons.append("the applicant failed the affordability checks")
        if valuation and valuation["verdict"] == "OVERPRICED":
            reasons.append("the property is also overpriced")

    # no valuation means we cant check the property so a human has to look at it
    elif valuation is None:
        decision, confidence = "REFER", "LOW"
        reasons.append("no valuation result so the property price couldnt be checked")

    # can afford it but the property is overpriced so the agents disagree
    elif valuation["verdict"] == "OVERPRICED":
        decision, confidence = "REFER", "MEDIUM"
        reasons.append("the applicant can afford it but the property looks overpriced")
        reasons.append("an underwriter should check the valuation before approving")

    # can afford it but the loan is too big for what the house is actually worth
    # .get uses True if theres no ltvOk so older valuation results still work
    elif not valuation.get("ltvOk", True):
        decision, confidence = "REFER", "MEDIUM"
        reasons.append(f"the applicant can afford it but the loan is {valuation['ltv']}% of the "
                       f"property value which is over the 90% limit")
        reasons.append("an underwriter should order a full valuation before approving")

    # can afford it and the price is fair or good so everything agrees
    else:
        decision, confidence = "APPROVE", "HIGH"
        reasons.append("the applicant passed the affordability checks")
        reasons.append(f"the property is {valuation['verdict'].lower()}")

    # no market result so say so instead of pretending it was checked
    if market is None:
        reasons.append("market conditions not checked the ecb rates couldnt be reached")
    else:
        reasons.append(f"irish mortgage rates are {market['trend'].lower()} "
                       f"the average is {market['mortgageRate']}%")
        # rising rates make repayments harder later so be less sure about approving
        if market["trend"] == "RISING" and decision == "APPROVE":
            confidence = "MEDIUM"
            reasons.append("rates are rising so repayments could get harder for the applicant")

    return {"decision": decision, "confidence": confidence, "reasons": reasons}


# puts everything into one structured credit memo
def make_credit_memo(application_id, affordability, valuation, decision, summary="", market=None):
    return {
        "application_id": application_id,
        "decision": decision["decision"],
        "confidence": decision["confidence"],
        "reasons": decision["reasons"],
        "affordability": affordability,
        "valuation": valuation,
        "market": market,
        "summary": summary,  # the llms written explanation goes here
    }


# saves the memo as a json file so the web portal console can show it
def save_log(memo):
    os.makedirs("logs", exist_ok=True)
    path = f"logs/{memo['application_id']}.json"
    with open(path, "w", encoding="utf-8") as f:
        json.dump(memo, f, indent=2)
    return path


# apr settings these are the banks pricing rules so agree the numbers with the team
APR_MARGINS = [(60, 0.0), (80, 0.2), (90, 0.4)]  # up to this ltv % add this much to the rate
HIGH_LTV_MARGIN = 0.6                             # anything over 90% ltv
GREEN_DISCOUNT = 0.25                             # 25 basis points off for energy efficient homes
GREEN_BERS = ["A1", "A2", "A3", "B1", "B2", "B3"]


# works out the rate offered to this borrower
# the market rate plus a margin for how risky the loan is minus a discount for green homes
def work_out_apr(base_rate, ltv, ber=None):
    margin = HIGH_LTV_MARGIN
    for limit, extra in APR_MARGINS:
        if ltv <= limit:
            margin = extra
            break

    apr = base_rate + margin
    reasons = [f"market rate {base_rate}%",
               f"plus {margin}% because the loan is {ltv:.0f}% of the property value"]

    if ber in GREEN_BERS:
        apr -= GREEN_DISCOUNT
        reasons.append(f"minus {GREEN_DISCOUNT}% green discount for a {ber} ber")

    return {"aprPercent": round(apr, 2), "reasons": reasons}