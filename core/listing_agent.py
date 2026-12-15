# the listing agent reads a property listing page and picks out the values for the app's form
# runs on local ollama so the listing is never sent to a cloud api
# the llm only finds the values the code converts them and checks every value is really in the listing
# needs ollama running with llama3.2:3b or whatever LISTING_MODEL is set to

import json
import os
import re

COUNTIES = ["Carlow", "Cavan", "Clare", "Cork", "Donegal", "Dublin", "Galway", "Kerry", "Kildare",
            "Kilkenny", "Laois", "Leitrim", "Limerick", "Longford", "Louth", "Mayo", "Meath",
            "Monaghan", "Offaly", "Roscommon", "Sligo", "Tipperary", "Waterford", "Westmeath",
            "Wexford", "Wicklow"]

# the old ber ratings the app models.py and the valuation model use
BER_RATINGS = ["A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3", "D1", "D2", "E1", "E2", "F", "G"]

# since may 2026 new bers use a simpler scale A0 A B C D E F G
# each one is changed to the closest old rating so the app and valuation model still work
# A0 is the new best rating so it goes to A1 the old best the others go to the middle of their letter
NEW_TO_OLD_BER = {"A0": "A1", "A": "A2", "B": "B2", "C": "C2", "D": "D1", "E": "E1", "F": "F", "G": "G"}

# listing words turned into the property types the app's form uses
# longer names first so "semi-detached" isnt matched as "detached"
PROPERTY_TYPES = [("end of terrace", "Terraced"), ("semi-detached", "Semi-D"), ("semi-d", "Semi-D"),
                  ("detached", "Detached"), ("terrace", "Terraced"), ("townhouse", "Terraced"),
                  ("apartment", "Apartment"), ("studio", "Apartment"), ("bungalow", "Bungalow"),
                  ("duplex", "Duplex")]

SQ_FT_TO_M2 = 0.092903  # one square foot in square metres

FIELDS = ["asking_price", "floor_area_m2", "bedrooms", "county", "property_type", "ber"]

QUESTION = """Here is the text of a property listing.

{text}

Find these values and copy each one EXACTLY as it is written in the listing, including any euro sign, commas or units.
- price: the asking price of the property, not stamp duty or price per square metre
- floor_area: the floor area of the property with its unit
- bedrooms: the number of bedrooms
- county: the county the property is in
- property_type: the type of property, for example Detached or Apartment
- ber: the BER energy rating

Reply with only JSON like {{"price": "...", "floor_area": "...", "bedrooms": "...", "county": "...", "property_type": "...", "ber": "..."}}
Use null for anything that is not in the listing. Do not guess."""


# step 1 and 2 the llm finds the values and copies them as written
def ask_model(text):
    from crewai import LLM, Agent, Crew, Task

    model = os.environ.get("LISTING_MODEL", "llama3.2:3b")
    llm = LLM(model=f"openai/{model}", base_url=os.environ.get("OLLAMA_BASE_URL", "http://localhost:11434/v1"),
              api_key="ollama", temperature=0)

    agent = Agent(
        role="Property Listing Reader",
        goal="Copy the property details out of a listing exactly as they are written",
        backstory="You read Irish property listings and copy out values. You never guess or work "
                  "anything out, if a value is not in the listing you say null.",
        llm=llm,
        verbose=False,
    )
    task = Task(description=QUESTION.format(text=text),
                expected_output="Only JSON with price, floor_area, bedrooms, county, property_type and ber.",
                agent=agent)

    return read_json(str(Crew(agents=[agent], tasks=[task]).kickoff()))


# pulls the json out of the reply even if the model adds words around it
def read_json(reply):
    start, end = reply.find("{"), reply.rfind("}")
    if start == -1 or end == -1:
        return {}
    try:
        return json.loads(reply[start:end + 1])
    except ValueError:
        return {}


# step 4 the verifier a value only counts if its really written in the listing
def in_listing(raw, text):
    raw, text = str(raw).lower().strip(), text.lower()
    # short values like a ber of "b" have to be a word on their own or the "b" in "bed" would count
    if 0 < len(raw) <= 3:
        return re.search(rf"(?<![a-z0-9]){re.escape(raw)}(?![a-z0-9])", text) is not None
    if raw and raw in text:
        return True
    # numbers can be written with or without commas eg 1950000 and 1,950,000
    digits = raw.replace(",", "")
    return digits.isdigit() and digits in text.replace(",", "")


# step 3 the tool that converts each value into the format the form needs

def first_number(raw):
    match = re.search(r"\d[\d,]*\.?\d*", str(raw))
    return float(match.group().replace(",", "")) if match else None


def to_price(raw):
    number = first_number(raw)
    return round(number) if number else None


def to_square_metres(raw):
    number = first_number(raw)
    if number is None:
        return None
    if re.search(r"sq\.?\s*f|ft|square f", str(raw).lower()):
        number = number * SQ_FT_TO_M2
    return round(number)


def to_bedrooms(raw):
    number = first_number(raw)
    return int(number) if number else None


def to_county(raw):
    for county in COUNTIES:
        if county.lower() in str(raw).lower():
            return county
    return None


def to_property_type(raw):
    for word, app_name in PROPERTY_TYPES:
        if word in str(raw).lower():
            return app_name
    return None


# old ratings are kept new scale ratings are changed to the closest old one
def to_ber(raw):
    rating = str(raw).upper().replace("BER", "").replace(":", "").strip()
    if rating in BER_RATINGS:
        return rating
    return NEW_TO_OLD_BER.get(rating)


CONVERTERS = {"price": ("asking_price", to_price), "floor_area": ("floor_area_m2", to_square_metres),
              "bedrooms": ("bedrooms", to_bedrooms), "county": ("county", to_county),
              "property_type": ("property_type", to_property_type), "ber": ("ber", to_ber)}


# checks and converts every value anything made up or unreadable comes back as None
def clean_values(raw, text):
    values = dict.fromkeys(FIELDS)
    for key, (field, convert) in CONVERTERS.items():
        found = raw.get(key)
        if found in (None, "", "null") or not in_listing(found, text):
            continue
        values[field] = convert(found)
    return values


# what marks /parseListing endpoint calls
# ask is the model step the tests swap it for a fake so they dont need ollama
def run_listing_agent(text, ask=ask_model):
    # step 1a nothing to read so dont bother the model
    if not text or not text.strip():
        return {"values": dict.fromkeys(FIELDS), "found": {}}

    found = ask(text)  # if ollama isnt running this raises and the endpoint says the parser is unavailable
    return {"values": clean_values(found, text), "found": found}


# testing run this with ollama open
if __name__ == "__main__":
    from listing_fetch import fetch_listing_text
    url = "https://www.daft.ie/for-sale/innisfree-22a-maryville-ballintemple-blackrock-co-cork/6741662"
    result = run_listing_agent(fetch_listing_text(url))
    print("model found:", result["found"])
    print("values:", result["values"])