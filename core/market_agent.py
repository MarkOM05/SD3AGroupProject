# the market and macro agent gemini searches the news with serper and explains the official ecb rates
# the numbers come from market.py the llm only adds the news and explains them
# needs GEMINI_API_KEY and SERPER_API_KEY set

import os

from crewai import LLM, Agent, Crew, Task
from crewai_tools import SerperDevTool


# returns a short summary of the market or None if it fails so the committee still runs
def run_market_agent(market):
    if market is None:
        return None
    try:
        llm = LLM(model="gemini/gemini-3.5-flash-lite", api_key=os.environ["GEMINI_API_KEY"], temperature=0)

        agent = Agent(
            role="Market and Macro Researcher",
            goal="Explain what current interest rates mean for Irish mortgage lending",
            backstory="You are an economist at an Irish bank. You use the official ECB figures you are "
                      "given for every number and search the news only to find out where rates are heading.",
            tools=[SerperDevTool(n_results=5)],
            llm=llm,
            verbose=True,
        )

        task = Task(
            description=f"Official figures from the ECB: {market}\n\n"
                        f"You must use the search tool before answering. Search the news for the ECB "
                        f"interest rate outlook and Irish mortgage rates. "
                        f"Then write 3 or 4 plain English sentences for a mortgage underwriter: the current "
                        f"rates, which way they are heading and what that means for borrowers. "
                        f"The ECB deposit rate and the average Irish mortgage rate are different numbers, "
                        f"never say they are the same or that one matches the other. "
                        f"Only use the official figures above for numbers.",
            expected_output="3 or 4 sentences about current rates and where they are heading.",
            agent=agent,
        )

        return str(Crew(agents=[agent], tasks=[task]).kickoff())
    except Exception as error:
        print("market agent failed:", error)
        return None


# testing
if __name__ == "__main__":
    from market import get_market
    market = get_market()
    print(market)
    print(run_market_agent(market))