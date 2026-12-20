# tests for working out the apr offered to a borrower
# run with pytest -v

from firestore_save import application_fields
from underwriting import work_out_apr


def test_low_ltv_gets_no_margin():
    assert work_out_apr(3.44, 55)["aprPercent"] == 3.44


def test_margin_goes_up_with_ltv():
    assert work_out_apr(3.44, 75)["aprPercent"] == 3.64
    assert work_out_apr(3.44, 85)["aprPercent"] == 3.84
    assert work_out_apr(3.44, 98.4)["aprPercent"] == 4.04


def test_limits_are_included():
    # exactly 80% ltv is in the 60 to 80 band
    assert work_out_apr(3.0, 80)["aprPercent"] == 3.2


def test_green_ber_gets_the_discount():
    assert work_out_apr(3.44, 85, "B2")["aprPercent"] == 3.59


def test_other_bers_dont():
    assert work_out_apr(3.44, 85, "C1")["aprPercent"] == 3.84
    assert work_out_apr(3.44, 85, None)["aprPercent"] == 3.84


def test_apr_has_reasons_for_the_memo():
    assert len(work_out_apr(3.44, 85, "A1")["reasons"]) == 3


def test_apr_is_saved_on_the_application():
    memo = {"valuation": None, "decision": "DECLINE", "summary": "memo", "aprPercent": 3.84}
    assert application_fields(memo)["aprPercent"] == 3.84