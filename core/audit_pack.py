"""
Builds the downloadable audit packs (PDF and CSV) for approved applications.
Used by the /applications/{app_id}/audit-pack endpoint in the main API.
"""

import csv
import io
import json
from xml.sax.saxutils import escape

from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import getSampleStyleSheet
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle


# the audit record fields, in the order they appear in the pack
AUDIT_FIELDS = [
    ("Application", "applicationId", "Application ID"),
    ("Application", "borrowerId", "Borrower ID"),
    ("Application", "loanType", "Loan type"),
    ("Application", "property", "Property"),
    ("Borrower figures", "income", "Annual gross income (EUR)"),
    ("Borrower figures", "debts", "Debts (EUR)"),
    ("Borrower figures", "deposit", "Deposit (EUR)"),
    ("Valuation", "valuation", "ML valuation (EUR)"),
    ("Loan terms", "principal", "Principal (EUR)"),
    ("Loan terms", "termMonths", "Term (months)"),
    ("Loan terms", "aprPercent", "APR (%)"),
    ("Decision", "creditMemo", "AI credit memo"),
    ("Decision", "underwriterReasoning", "Underwriter reasoning"),
    ("Decision", "underwriterId", "Approved by (underwriter ID)"),
]


def audit_pack_rows(app_id, application, verification):
    # every line of the pack as (section, field, value), used by both CSV and PDF
    record = json.loads(application["auditRecord"])
    rows = [(section, label, record.get(key)) for section, key, label in AUDIT_FIELDS]

    rows += [
        ("Approval", "Status", application.get("status")),
        ("Approval", "Approved at", application.get("updatedAt")),
        ("Blockchain", "Loan token ID", application.get("tokenId")),
        ("Blockchain", "Audit hash", application.get("auditHash")),
        ("Blockchain", "Mint transaction", application.get("txHash")),
        ("Blockchain", "Audit transaction", application.get("auditTxHash")),
    ]
    for key, value in verification.items():
        rows.append(("Verification", key, value))

    # empty values show as blank, not "None"
    return [(section, field, "" if value is None else str(value)) for section, field, value in rows]


def audit_pack_csv(rows):
    buffer = io.StringIO()
    writer = csv.writer(buffer)
    writer.writerow(["Section", "Field", "Value"])
    writer.writerows(rows)
    return buffer.getvalue().encode("utf-8")


def audit_pack_pdf(app_id, rows):
    buffer = io.BytesIO()
    pdf = SimpleDocTemplate(buffer, pagesize=A4, title=f"Audit pack {app_id}",
                            leftMargin=40, rightMargin=40, topMargin=40, bottomMargin=40)
    styles = getSampleStyleSheet()
    cell = styles["BodyText"]
    story = [
        Paragraph("AL Agentic Lender - Audit Pack", styles["Title"]),
        Paragraph(f"Application {app_id}", styles["Heading3"]),
        Spacer(1, 12),
    ]

    # one table per section, Paragraph cells so long text like the credit memo wraps
    sections = []
    for section, field, value in rows:
        if not sections or sections[-1][0] != section:
            sections.append((section, []))
        # escape so & and < in the text dont break the PDF markup
        sections[-1][1].append([Paragraph(escape(field), cell),
                                Paragraph(escape(value).replace("\n", "<br/>"), cell)])

    for section, table_rows in sections:
        story.append(Paragraph(section, styles["Heading2"]))
        table = Table(table_rows, colWidths=[160, 355])
        table.setStyle(TableStyle([
            ("GRID", (0, 0), (-1, -1), 0.5, colors.grey),
            ("BACKGROUND", (0, 0), (0, -1), colors.whitesmoke),
            ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ]))
        story += [table, Spacer(1, 10)]

    pdf.build(story)
    return buffer.getvalue()
