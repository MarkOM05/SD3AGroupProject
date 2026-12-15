from datetime import datetime
from enum import Enum
from typing import Literal, Optional
from pydantic import BaseModel, EmailStr, Field

BER = Literal["A1","A2","A3","B1","B2","B3","C1","C2","C3","D1","D2","E1","E2","F","G"]
Role = Literal["borrower", "broker", "underwriter"]
Decision = Literal["Approve", "Conditionally Approve", "Decline"]

class Status(str, Enum):
    submitted = "Submitted"
    ai_deliberated = "AI Deliberated"
    approved = "Underwriter Approved"
    approving = "Approving"  # chain transactions in progress
    funded = "Funded"
    closed = "Closed"
    declined = "Declined"

# ---------- what clients SEND ----------
class PropertySpec(BaseModel):          # used by /valuation
    county: str
    sizeSqm: int = Field(gt=0)
    bedrooms: int = Field(ge=0)
    type: str
    berRating: BER
    askingPrice: int

class Property(PropertySpec):
    askingPrice: int = Field(gt=0)

class ApplicationForm(BaseModel):     # borrowerId comes from the login token
    #loanType: Literal["Mortgage", "HELOC"]
    adults:int = Field(ge=0)
    children:int = Field(ge=0)
    isFirstTime: bool = Field(ge=False)
    income: int = Field(gt=0)
    debts: int = Field(ge=0)
    deposit: int = Field(ge=0)
    termYears: int = Field(ge=1, le=40)
    propertyValue: int = Field(gt=0)
    property: Optional[PropertySpec] = None

class AffordabilityIn(BaseModel):
    income: int = Field(gt=0)
    debts: int = Field(ge=0)
    deposit: int = Field(ge=0)
    propertyValue: int = Field(gt=0)
    termYears: int = Field(ge=5, le=35)

class StressTestCreate(BaseModel):
    rateShockBps: int = Field(ge=100, le=300)

class ParseRequest(BaseModel):
    url: str = Field(min_length=1, max_length=500)

# ---------- what is STORED / returned ----------
class Application(ApplicationForm):
    borrowerId: str
    brokerId: str | None = None
    status: Status = Status.submitted
    mlValuation: int | None = None
    ltv: float | None = None              # percent, e.g. 82.5
    ltvBand: str | None = None
    dti: float | None = None              # percent, e.g. 34.0
    approvalLikelihood: float | None = None   # percent, 0-100
    riskTier: str | None = None
    decision: Decision | None = None
    aprBps: int | None = None             # 425 = 4.25%
    creditMemo: str | None = None
    auditHash: str | None = None
    tokenId: int | None = None
    txHash: str | None = None
    auditTxHash: str | None = None
    auditRecord: str | None = None        # exact JSON text that was hashed
    approvedBy: str | None = None         # underwriter's user ID
    createdAt: datetime
    updatedAt: datetime | None = None

class User(BaseModel):
    name: str
    role: Role
    email: EmailStr
    assignedBrokerId: str | None = None
    createdAt: datetime

class AgentLog(BaseModel):
    agentName: str
    modelUsed: str
    reasoning: str
    output: dict | None = None
    confidence: float = Field(ge=0, le=100)
    timestamp: datetime

class Document(BaseModel):
    fileName: str
    fileType: str
    storagePath: str
    uploadedBy: str
    uploadedAt: datetime

class Message(BaseModel):
    senderId: str
    senderRole: Role
    text: str
    timestamp: datetime
    read: bool = False

class Payment(BaseModel):
    applicationId: str
    userId: str
    amount: int                           # cents
    currency: str
    purpose: Literal["fast_track_appraisal", "verification_fee"]
    provider: Literal["stripe", "paypal"]
    status: Literal["pending", "succeeded", "failed"]
    createdAt: datetime

class Review(BaseModel):
    userId: str
    rating: int = Field(ge=1, le=5)
    comment: str
    createdAt: datetime

class SupportTicket(BaseModel):
    userId: str
    subject: str
    message: str
    status: Literal["open", "closed"] = "open"
    createdAt: datetime

class StressTest(StressTestCreate):
    createdBy: str
    portfolioSnapshot: dict
    results: dict
    createdAt: datetime

class ApprovalIn(BaseModel):
    # The underwriter's decision. Everything else (borrower, property,
    # deposit, term) is loaded from Firestorethe underwriter comes from the login token.

    aprPercent: float = Field(ge=0, le=100)
    creditMemo: str = Field(min_length=1)

class CheckoutRequest(BaseModel):
    applicationId: str
    purpose: str