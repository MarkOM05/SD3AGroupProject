# tests for the affordability checks with the new fields from the api
# run with pytest -v

from affordibility import check_affordability

house = dict(income=95000, debts=250, deposit=42000, propertyValue=420000, termYears=30)


def test_first_time_buyer_gets_the_higher_limit():
    assert check_affordability(**house, isFirstTime=True)["reasons"][0].startswith("PASS")


def test_not_first_time_buyer_gets_the_lower_limit():
    assert check_affordability(**house, isFirstTime=False)["reasons"][0].startswith("FAIL")


def test_children_add_living_costs():
    no_kids = check_affordability(**house, adults=1, children=0)["reasons"][3]
    two_kids = check_affordability(**house, adults=1, children=2)["reasons"][3]
    assert no_kids != two_kids


def test_works_without_the_new_fields_like_before():
    assert check_affordability(**house)["decision"] in ("PASS", "FAIL")


def test_higher_interest_rate_means_higher_repayments():
    low = check_affordability(**house, interest_rate=3.0)["monthly_repayment"]
    high = check_affordability(**house, interest_rate=4.5)["monthly_repayment"]
    assert high > low