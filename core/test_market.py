# tests for the market agents calculations these use made up ecb data so they dont need the internet
# run with pytest -v

from market import check_market, read_csv, work_out_trend

ecb = [("2026-11-01", 2.0)]
rising = [("2026-06", 3.70), ("2026-08", 3.80), ("2026-10", 3.95)]
falling = [("2026-06", 4.10), ("2026-08", 3.95), ("2026-10", 3.85)]
stable = [("2026-06", 3.80), ("2026-08", 3.85), ("2026-10", 3.82)]


# reading the ecbs csv

def test_reads_the_ecb_csv():
    text = "KEY,TIME_PERIOD,OBS_VALUE\nMIR.X,2026-09,3.91\nMIR.X,2026-10,3.88\n"
    assert read_csv(text) == [("2026-09", 3.91), ("2026-10", 3.88)]


# the trend

def test_rates_going_up_are_rising():
    assert work_out_trend(rising) == "RISING"


def test_rates_going_down_are_falling():
    assert work_out_trend(falling) == "FALLING"


def test_small_changes_are_stable():
    assert work_out_trend(stable) == "STABLE"


# the market result

def test_uses_the_newest_rates():
    market = check_market(ecb, rising)
    assert market["ecbRate"] == 2.0
    assert market["mortgageRate"] == 3.95
    assert market["ratesFrom"] == "2026-10"


def test_market_has_reasons_for_the_logs():
    assert len(check_market(ecb, rising)["reasons"]) == 3