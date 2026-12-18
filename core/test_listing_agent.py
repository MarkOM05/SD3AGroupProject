# tests for the listing agent these use a fake model so they dont need ollama
# run with pytest -v

from listing_agent import (clean_values, in_listing, read_json, run_listing_agent, to_ber,
                           to_bedrooms, to_county, to_price, to_property_type, to_square_metres)

# the real text marks fetcher gave for a daft listing
DAFT = """title: Innisfree, 22a Maryville, Ballintemple, Blackrock, Co. Cork, T12D5PN
price: €1,950,000
numBedrooms: 4 Bed
numBathrooms: 5 Bath
propertyType: Detached
ber.rating: B2
floorArea.value: 301
propertySize: 301 m²
stampDutyValue: €47,000
pricePerSqM: €6,478
addressDetails.addressRegion: Cork"""

# what the model should copy out of it
GOOD = {"price": "€1,950,000", "floor_area": "301 m²", "bedrooms": "4 Bed", "county": "Co. Cork",
        "property_type": "Detached", "ber": "B2"}


def fake_model(reply):
    return lambda text: reply


# the whole agent

def test_full_listing_gives_all_six_values():
    values = run_listing_agent(DAFT, fake_model(GOOD))["values"]
    assert values == {"asking_price": 1950000, "floor_area_m2": 301, "bedrooms": 4,
                      "county": "Cork", "property_type": "Detached", "ber": "B2"}


def test_empty_page_gives_empty_values_without_asking_the_model():
    def model_should_not_run(text):
        raise AssertionError("the model was asked")
    values = run_listing_agent("   ", model_should_not_run)["values"]
    assert all(value is None for value in values.values())


def test_page_that_isnt_a_listing_gives_empty_values():
    nothing = dict.fromkeys(GOOD)
    values = run_listing_agent("Cookies policy. Sign in to Daft.", fake_model(nothing))["values"]
    assert all(value is None for value in values.values())


def test_missing_ber_is_empty_others_still_returned():
    no_ber = dict(GOOD, ber=None)
    values = run_listing_agent(DAFT, fake_model(no_ber))["values"]
    assert values["ber"] is None
    assert values["asking_price"] == 1950000


def test_ollama_not_running_raises_so_the_api_can_say_so():
    def ollama_down(text):
        raise ConnectionError("ollama not running")
    try:
        run_listing_agent(DAFT, ollama_down)
        assert False, "should have raised"
    except ConnectionError:
        pass


# the verifier

def test_made_up_value_is_removed():
    made_up = dict(GOOD, bedrooms="6 Bed", ber="A1")
    values = clean_values(made_up, DAFT)
    assert values["bedrooms"] is None
    assert values["ber"] is None
    assert values["county"] == "Cork"


def test_verifier_accepts_numbers_with_or_without_commas():
    assert in_listing("1950000", DAFT)
    assert in_listing("€1,950,000", DAFT)
    assert not in_listing("€2,000,000", DAFT)


# the converters

def test_price_with_euro_and_commas():
    assert to_price("€475,000") == 475000


def test_square_feet_converted_to_square_metres():
    assert to_square_metres("1,200 sq. ft.") == 111


def test_square_metres_left_alone():
    assert to_square_metres("301 m²") == 301


def test_bedrooms_from_text():
    assert to_bedrooms("4 Bed") == 4


def test_county_from_address_words():
    assert to_county("Co. Cork") == "Cork"
    assert to_county("Dublin 6") == "Dublin"
    assert to_county("Belfast") is None


def test_property_types_match_the_app():
    assert to_property_type("Semi-Detached House") == "Semi-D"
    assert to_property_type("End of Terrace") == "Terraced"
    assert to_property_type("Detached") == "Detached"


def test_old_ber_ratings_kept():
    assert to_ber("b2") == "B2"
    assert to_ber("BER: C1") == "C1"


def test_new_ber_scale_changed_to_closest_old_rating():
    assert to_ber("A0") == "A1"
    assert to_ber("B") == "B2"
    assert to_ber("d") == "D1"
    assert to_ber("G") == "G"


def test_not_a_ber_is_empty():
    assert to_ber("Exempt") is None


def test_new_scale_ber_from_a_real_listing():
    new_scale = DAFT.replace("ber.rating: B2", "ber.rating: A0")
    values = run_listing_agent(new_scale, fake_model(dict(GOOD, ber="A0")))["values"]
    assert values["ber"] == "A1"


def test_made_up_one_letter_ber_is_removed():
    # the b in "bed" doesnt count as a ber of b
    assert not in_listing("B", "numBedrooms: 4 Bed")


# reading the models reply

def test_reads_json_with_words_around_it():
    assert read_json('Sure here it is {"price": "€1"} thanks') == {"price": "€1"}


def test_bad_reply_gives_nothing():
    assert read_json("I could not find anything") == {}