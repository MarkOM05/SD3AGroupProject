# tests for the affordability calculations mostly the borderline cases
# updated for the core version which takes the api fields and works out net income itself
# run with pytest -v

from affordibility import check_affordability, monthly_repayment


# makes a normal couple that can afford it each test changes one thing so only one check gets tested
def application(**changes):
    details = dict(income=100000, debts=0, deposit=75000, propertyValue=375000, termYears=30,
                   isFirstTime=True, adults=2, children=0, interest_rate=3.5)
    details.update(changes)
    return check_affordability(**details)


# the reasons come back in the same order every time
LTI, LTV, STRESS, LEFT_OVER = 0, 1, 2, 3


def test_repayment_matches_known_value():
    # 300k over 30 years at 4% should be 1432.25 a month
    assert round(monthly_repayment(300000, 4.0, 30), 2) == 1432.25


def test_comfortable_application_passes():
    assert application()["decision"] == "PASS"


# loan to income tests limit is 4x for first time buyers and 3.5x for everyone else

def test_exactly_4x_income_passes_the_income_check():
    # 400k loan on 100k income is exactly 4x
    assert application(propertyValue=500000, deposit=100000)["reasons"][LTI].startswith("PASS")


def test_just_over_4x_income_fails_the_income_check():
    # 401k loan is just over 4x
    result = application(propertyValue=501000, deposit=100000)
    assert result["reasons"][LTI].startswith("FAIL")
    assert result["decision"] == "FAIL"


def test_second_time_buyer_has_lower_limit():
    # 3.8x is fine for a first time buyer but over the 3.5x limit for anyone else
    assert application(propertyValue=475000, deposit=95000)["reasons"][LTI].startswith("PASS")
    assert application(propertyValue=475000, deposit=95000, isFirstTime=False)["reasons"][LTI].startswith("FAIL")


# loan to value tests deposit has to be at least 10%

def test_exactly_10_percent_deposit_passes():
    assert application(propertyValue=300000, deposit=30000)["decision"] == "PASS"


def test_just_under_10_percent_deposit_fails():
    result = application(propertyValue=300000, deposit=29000)
    assert result["reasons"][LTV].startswith("FAIL")
    assert result["decision"] == "FAIL"


# stress test repayments at the rate plus 2 has to be 35% or less of net income

def test_affordable_on_more_income_but_fails_stress_test_on_less():
    assert application(income=65000, propertyValue=300000, deposit=60000)["decision"] == "PASS"
    result = application(income=62000, propertyValue=300000, deposit=60000)
    assert result["reasons"][STRESS].startswith("FAIL")
    assert result["decision"] == "FAIL"


def test_debts_can_tip_it_into_fail():
    # passes with no debts but fails with a 1000 a month car loan
    assert application(propertyValue=400000, deposit=100000)["decision"] == "PASS"
    assert application(propertyValue=400000, deposit=100000, debts=1000)["decision"] == "FAIL"


# money left over cant go below zero

def test_children_can_leave_too_little_left_over():
    # 3 kids is fine but a 4th adds enough living costs that theres nothing left
    assert application(children=3)["decision"] == "PASS"
    result = application(children=4)
    assert result["reasons"][LEFT_OVER].startswith("FAIL")
    assert result["decision"] == "FAIL"


# the market agents rate gets used when its passed in

def test_interest_rate_from_market_is_used():
    assert "Interest rate of 4.2%" in application(interest_rate=4.2)["assumptions"]