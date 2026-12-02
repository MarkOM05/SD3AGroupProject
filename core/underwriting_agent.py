# the underwriting strategist agent usuing crewai and gemini
# the rules in underwriting.py make the decision the council of 3 models checks it then gemini writes the credit memo
# needs GEMINI_API_KEY GROQ_API_KEY and FIREBASE_KEY_PATH set and ollama running
# run_underwriting() does the whole thing for one application so the api can call it

import os

from affordibility import check_affordability
from underwriting import make_credit_memo, make_decision, save_log
from valuation import check_valuation
from council import council_logs, run_council


# gemini writes the credit memo explaining the decision
# flash lite because the free tier allows 500 requests a day instead of 20
def write_memo(affordability, valuation, decision, verbose=False):
    from crewai import LLM, Agent, Crew, Task

    llm = LLM(model="gemini/gemini-3.5-flash-lite", api_key=os.environ["GEMINI_API_KEY"], temperature=0)

    agent = Agent(
        role="Underwriting Strategist",
        goal="Explain the committees lending decision in a clear credit memo for a bank underwriter",
        backstory="You are a senior underwriter at an Irish bank. You read the results from the "
                  "affordability and valuation agents and the final decision. You never change the "
                  "decision you explain it using the real figures and point out any risks.",
        llm=llm,
        verbose=verbose,
    )

    task = Task(
        description=f"Write a short credit memo for this mortgage application.\n\n"
                    f"Affordability result: {affordability}\n\n"
                    f"Valuation result: {valuation}\n\n"
                    f"Final decision: {decision}\n\n"
                    f"Start with the decision and confidence exactly as given. "
                    f"mlValuation is the machine learning models estimate of the property value not a surveyors valuation. "
                    f"The loan amount is in the affordability result use that exact figure. "
                    f"Then explain in plain English why using the figures, and list any risks the underwriter should know.",
        expected_output="A short credit memo starting with the decision and confidence, then the "
                        "reasons and risks.",
        agent=agent,
    )

    return str(Crew(agents=[agent], tasks=[task]).kickoff())


# runs every step for one application and returns the credit memo
def run_underwriting(application_id, income, debts, deposit, termYears,
                     county, sizeSqm, bedrooms, type, berRating, askingPrice,
                     save=True, verbose=False):
    # 1 get the other agents results
    affordability = check_affordability(income=income, debts=debts, deposit=deposit,
                                        propertyValue=askingPrice, termYears=termYears)
    #valuation = check_valuation(county=county, sizeSqm=sizeSqm, bedrooms=bedrooms, type=type,
                                #berRating=berRating, askingPrice=askingPrice, deposit=deposit)

    # 2 the rules make the decision
    #decision = make_decision(affordability, valuation)
    decision = make_decision(affordability)

    # the council of 3 models votes on it too
    #council = run_council(affordability, valuation, decision["decision"])
    council = run_council(affordability, decision["decision"])

    # if the council disagrees with the rules a human should check it
    if council["decision"] != decision["decision"]:
        decision["decision"] = "REFER"
        decision["confidence"] = "MEDIUM"
        decision["reasons"].append(f"the council voted {council['decision']} which disagrees with the rules")

    # 3 gemini writes the credit memo
    # if gemini is down we still return the decision just without the written summary
    try:
        #summary = write_memo(affordability, valuation, decision, verbose)
        summary = write_memo(affordability, decision, verbose)
    except Exception as error:
        summary = f"credit memo could not be written: {error}"

    #memo = make_credit_memo(application_id, affordability, valuation, decision, summary)
    memo = make_credit_memo(application_id, affordability, decision, summary)
    memo["council"] = council

    # 4 save everything so the web portal can show it
    if save:
        from firestore_save import save_to_firestore
        save_log(memo)
        save_to_firestore(application_id, memo, council_logs(council))

    return memo


# run directly for testing: python underwriting_agent.py
if __name__ == "__main__":
    memo = run_underwriting("Yor8jXFsTgscYZ5QM8K5", income=95000, debts=250, deposit=42000,
                            termYears=30, county="Cork", sizeSqm=110, bedrooms=3, type="Semi-D",
                            berRating="C1", askingPrice=420000, verbose=True)
    print("\n council:", memo["council"]["summary"])
    print(" strategists decision:", memo["decision"], "confidence:", memo["confidence"])