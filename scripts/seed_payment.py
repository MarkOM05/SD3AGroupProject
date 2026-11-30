"""
seed_payment.py - Add one test payment to Firestore for AL (Agentic Lender).

Usage:
    pip install firebase-admin "pydantic[email]"
    # put serviceAccountKey.json next to this file (NEVER commit it)
    # keep this file in al-core/ next to models.py
    # run seed.py first so the borrower account and applications exist
    python seed_payment.py

Safe to re-run: the payment uses a fixed ID, so a second run overwrites
instead of duplicating. Nothing else is created or changed, and no Auth
accounts or role claims are touched.

The document is checked against models.Payment before it is written.
All values below are placeholders.
"""
import sys
from datetime import datetime, timezone

import firebase_admin
from firebase_admin import auth, credentials, firestore

from models import Payment

KEY_PATH = "serviceAccountKey.json"

PAYMENT_ID = "pay_002"
APPLICATION_ID = "app_002_deliberated"
BORROWER_EMAIL = "milo@gmail.com"

cred = credentials.Certificate(KEY_PATH)
project_id = cred.project_id
answer = input(
    f"This writes one test payment to Firebase project '{project_id}'.\n"
    "Type the project id to continue: "
).strip()
if answer != project_id:
    sys.exit("Aborted.")

firebase_admin.initialize_app(cred)
db = firestore.client()

# Look up the existing borrower (read-only; does not create or modify the account)
try:
    borrower_uid = auth.get_user_by_email(BORROWER_EMAIL).uid
except auth.UserNotFoundError:
    sys.exit(f"No Auth user {BORROWER_EMAIL}. Run seed.py first.")

if not db.collection("applications").document(APPLICATION_ID).get().exists:
    sys.exit(f"Application {APPLICATION_ID} not found. Run seed.py first.")

data = {
    "applicationId": APPLICATION_ID,
    "userId": borrower_uid,
    "amount": 4900, "currency": "eur",       # minor units (cents)
    "purpose": "fast_track_appraisal", "provider": "stripe",
    "status": "succeeded",
    "createdAt": datetime.now(timezone.utc),
}

Payment(**data)  # raises ValidationError on wrong types, values or missing fields
unknown = sorted(set(data) - set(Payment.model_fields))
if unknown:  # catches misnamed fields, which Pydantic would otherwise ignore
    print(f"  note: payment has fields not in Payment: {unknown}")

ref = db.collection("payments").document(PAYMENT_ID)
ref.set(data)
print(f"Wrote {ref.path} in project '{project_id}' "
      f"(application {APPLICATION_ID}, user {borrower_uid}).")
