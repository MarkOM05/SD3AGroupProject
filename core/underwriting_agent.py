# the underwriting strategist runs the whole committee on an application the api passes in
# the rules in underwriting.py make the decision the council of 3 models checks it then gemini writes the credit memo
# needs GEMINI_API_KEY GROQ_API_KEY SERPER_API_KEY and FIREBASE_KEY_PATH set and ollama running
# marks api reads the application and passes it in this file never reads from firestore it only writes the results

import os

from crewai import LLM, Agent, Crew, Task

from affordibility import DEFAULT_INTEREST_RATE, check_affordability
from council import council_logs, run_council
from firestore_save import save_to_firestore
from market import get_market
from market_agent import run_market_agent
from underwriting import make_credit_memo, make_decision, save_log, work_out_apr
from valuation import check_valuation


# without property details the model cant value it
# if the model files are missing or it breaks carry on without a valuation
# make_decision already refers it to a human when theres no valuation
def run_valuation(application):
    house = application.get("property")
    if not house:
        return None
    try:
        return check_valuation(**house, deposit=application["deposit"])
    except Exception as error:
        print("valuation failed:", error, flush=True)
        return None


# gemini writes the credit memo explaining the decision
def write_memo(affordability, valuation, decision, market, verbose=False):
    # flash lite because the free tier allows 500 requests a day instead of 20
    llm = LLM(model="gemini/gemini-3.5-flash-lite", api_key=os.environ["GEMINI_API_KEY"], temperature=0)

    agent = Agent(
        role="Underwriting Strategist",
        goal="Explain the committees lending decision in a clear credit memo for a bank underwriter",
        backstory="You are a senior underwriter at an Irish bank. You read the results from the "
                  "affordability, valuation and market agents and the final decision. You never change the "
                  "decision you explain it using the real figures and point out any risks.",
        llm=llm,
        verbose=verbose,  # off on the server so the render logs stay readable
    )

    task = Task(
        description=f"Write a short credit memo for this mortgage application.\n\n"
                    f"Affordability result: {affordability}\n\n"
                    f"Valuation result: {valuation}\n\n"
                    f"Market result: {market}\n\n"
                    f"Final decision: {decision}\n\n"
                    f"Start with the decision and confidence exactly as given. "
                    f"mlValuation is the machine learning models estimate of the property value not a surveyors valuation. "
                    f"If the valuation result is None the application had no property details so it wasnt valued. "
                    f"The loan amount is in the affordability result use that exact figure. "
                    f"If the market result is None the ecb rates couldnt be reached. "
                    f"The ECB deposit rate and the average Irish mortgage rate are different numbers, "
                    f"never say they are the same or that one matches the other. "
                    f"Then explain in plain English why using the figures, and list any risks the underwriter should know.",
        expected_output="A short credit memo starting with the decision and confidence, then the "
                        "reasons and risks.",
        agent=agent,
    )

    return str(Crew(agents=[agent], tasks=[task]).kickoff())


# runs every agent on one application and saves the results
# application is the dictionary marks api gives us with the fields from models.py
def run_committee(app_id, application, verbose=False):
    # 1 the market agent goes first so affordability can use the current interest rate
    market = get_market()
    if market:
        # the summary is extra so if the market agent fails keep the rates without it
        try:
            market_summary = run_market_agent(market)
            if market_summary:
                market["summary"] = market_summary
        except Exception as error:
            print("market agent failed:", error, flush=True)
    interest_rate = market["mortgageRate"] if market else DEFAULT_INTEREST_RATE
    print("interest rate used:", interest_rate, flush=True)

    # 2 the other agents results using the applications real numbers
    affordability = check_affordability(income=application["income"], debts=application.get("debts", 0),
                                        deposit=application["deposit"],
                                        propertyValue=application["propertyValue"],
                                        termYears=application.get("termYears", 30),
                                        isFirstTime=application.get("isFirstTime", True),
                                        adults=application.get("adults", 1),
                                        children=application.get("children", 0),
                                        interest_rate=interest_rate)
    valuation = run_valuation(application)

    # 3 the rules make the decision
    decision = make_decision(affordability, valuation, market)

    # the council of 3 models votes on it too
    council = run_council(affordability, valuation, decision["decision"], market=market)
    print("council:", council["summary"], flush=True)

    # if the council disagrees with the rules a human should check it
    if council["decision"] != decision["decision"]:
        decision["decision"] = "REFER"
        decision["confidence"] = "MEDIUM"
        decision["reasons"].append(f"the council voted {council['decision']} which disagrees with the rules")

    # the rate offered to this borrower uses the valuation ltv if there is one otherwise the asking price
    ltv = valuation["ltv"] if valuation else affordability["loan"] / application["propertyValue"] * 100
    ber = (application.get("property") or {}).get("berRating")
    apr = work_out_apr(interest_rate, ltv, ber)
    decision["reasons"].append(f"apr offered {apr['aprPercent']}% (" + ", ".join(apr["reasons"]) + ")")
    print("apr offered:", apr["aprPercent"], flush=True)

    # 4 gemini writes the memo
    # if gemini is down we still save the decision just without the written summary
    try:
        summary = write_memo(affordability, valuation, decision, market, verbose)
    except Exception as error:
        summary = f"credit memo could not be written: {error}"

    # 5 save the results to firestore so the web portal can show them
    memo = make_credit_memo(app_id, affordability, valuation, decision, summary, market)
    memo["council"] = council
    memo["aprPercent"] = apr["aprPercent"]
    path = save_log(memo)
    print("saved to firestore at", save_to_firestore(app_id, memo, council_logs(council)), flush=True)

    print("strategists decision:", decision["decision"], "confidence:", decision["confidence"], flush=True)
    print("credit memo saved to", path, flush=True)
    return memo


# this only runs when you press run yourself not when the api imports the file
# a test application shaped like what the api sends the results get saved onto the test id
if __name__ == "__main__":
    test_application = dict(income=120000, debts=250, deposit=40000, propertyValue=100000,
                            termYears=30, isFirstTime=True, adults=1, children=0,
                            property=dict(county="Cork", sizeSqm=100, bedrooms=2, type="Semi-D",
                                          berRating="A1", askingPrice=100000))
    run_committee("jcucPEIBWTRap7OYS88V", test_application, verbose=True)