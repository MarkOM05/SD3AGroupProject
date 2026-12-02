# the market and macro agents calculations gets the official interest rates from the ecb
# no llm here so it can be tested the llm in market_agent.py only explains these numbers
import csv
import io

import requests

ECB_URL = "https://data-api.ecb.europa.eu/service/data/{}?lastNObservations={}&format=csvdata"
ECB_RATE = "FM/B.U2.EUR.4F.KR.DFR.LEV"                # the ecbs deposit facility rate its main policy rate
IRISH_MORTGAGE_RATE = "MIR/M.IE.B.A2C.A.R.A.2250.EUR.N"  # average rate on new irish mortgages each month
MONTHS = 6            # how many months of mortgage rates to look at for the trend
TREND_CHANGE = 0.10   # rates moving more than 0.1 points over those months counts as rising or falling


# turns the ecbs csv into a list of (date, rate) oldest first
def read_csv(text):
    return [(row["TIME_PERIOD"], float(row["OBS_VALUE"])) for row in csv.DictReader(io.StringIO(text))]


# downloads the latest values of one ecb series
def download(series, count):
    response = requests.get(ECB_URL.format(series, count), timeout=20)
    response.raise_for_status()
    return read_csv(response.text)


# compares the oldest and newest rate to see which way rates are going
def work_out_trend(rates):
    change = rates[-1][1] - rates[0][1]
    if change > TREND_CHANGE:
        return "RISING"
    if change < -TREND_CHANGE:
        return "FALLING"
    return "STABLE"


# puts the official numbers together into the market result
def check_market(ecb_rates, mortgage_rates):
    ecb_rate = ecb_rates[-1][1]
    mortgage_rate = round(mortgage_rates[-1][1], 2)
    trend = work_out_trend(mortgage_rates)
    return {
        "ecbRate": ecb_rate,
        "mortgageRate": mortgage_rate,
        "trend": trend,
        "ratesFrom": mortgage_rates[-1][0],
        "reasons": [
            f"the ecb deposit rate is {ecb_rate}%",
            f"the average rate on new irish mortgages was {mortgage_rate}% in {mortgage_rates[-1][0]}",
            f"irish mortgage rates are {trend.lower()} since {mortgage_rates[0][0]} "
            f"({mortgage_rates[0][1]:.2f}% to {mortgage_rate}%)",
        ],
    }


# gets the market result or None if the ecb cant be reached so the committee still runs
def get_market():
    try:
        return check_market(download(ECB_RATE, 1), download(IRISH_MORTGAGE_RATE, MONTHS))
    except Exception as error:
        print("couldnt get the ecb rates:", error)
        return None