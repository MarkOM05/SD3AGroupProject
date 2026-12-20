import { useState, useEffect } from "react";
import { auth, db } from "../firebase";
import {
  collection,
  getDocs,
  query,
  where,
  doc,
  getDoc,
} from "firebase/firestore";
import { onAuthStateChanged } from "firebase/auth";
const API_BASE_URL = "https://sd3agroupproject.onrender.com";

function formatEuro(value) {
  return new Intl.NumberFormat("en-IE", {
    style: "currency",
    currency: "EUR",
    maximumFractionDigits: 0,
  }).format(value);
}

function Applications() {
  const [selectedApplication, setSelectedApplication] = useState(null);
  const [applications, setApplications] = useState([]);
  const [loading, setLoading] = useState(true);
  const [searchTerm, setSearchTerm] = useState("");
  const [userRole, setUserRole] = useState("");
  const [aprPercent, setAprPercent] = useState("");
  const [creditMemo, setCreditMemo] = useState("");
  const [approving, setApproving] = useState(false);
  const [declining, setDeclining] = useState(false);
  const [approvalMessage, setApprovalMessage] = useState("");
  const [filteredApplications, setFilteredApplications] = useState([]);
  const processingCount = applications.filter((application) => {
    const status = (application.status || "").toLowerCase();
    return (
      status === "submitted" ||
      status === "approving" ||
      status === "needs manual review"
    );
  }).length;

  const pendingCount = applications.filter((application) => {
    return (application.status || "").toLowerCase() === "applied";
  }).length;

  const aiDeliberatedCount = applications.filter((application) => {
    return (application.status || "").toLowerCase() === "ai deliberated";
  }).length;

  const approvedCount = applications.filter((application) => {
    const status = (application.status || "").toLowerCase();

    return status === "underwriter approved" || status === "funded";
  }).length;

  async function handleApprove() {
    if (!selectedApplication) {
      return;
    }

    const user = auth.currentUser;

    if (!user) {
      setApprovalMessage("Please sign in again.");
      return;
    }

    if (creditMemo.trim() === "") {
      setApprovalMessage("Please enter a reason for approval.");
      return;
    }

    setApproving(true);
    setApprovalMessage("");

    try {
      const token = await user.getIdToken();

      const response = await fetch(
        API_BASE_URL + "/applications/" + selectedApplication.id + "/approve",
        {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Authorization: "Bearer " + token,
          },
          body: JSON.stringify({
            underwriterReasoning: creditMemo.trim(),
          }),
        },
      );

      const result = await response.json();

      if (!response.ok) {
        throw new Error(result.detail || "Approval failed.");
      }

      setApprovalMessage("Application approved successfully!");
      setSelectedApplication({
        ...selectedApplication,
        status: result.status,
      });

      setApplications((currentApplications) =>
        currentApplications.map((application) => {
          if (application.id === selectedApplication.id) {
            return { ...application, status: result.status };
          }

          return application;
        }),
      );
    } catch (error) {
      console.error("Approval error:", error);
      setApprovalMessage(error.message);
    } finally {
      setApproving(false);
    }
  }

  async function handleDecline() {
    if (!selectedApplication) {
      return;
    }

    setDeclining(true);
    setApprovalMessage("");

    try {
      const user = auth.currentUser;

      if (!user) {
        throw new Error("You must be logged in.");
      }

      const token = await user.getIdToken();

      const response = await fetch(
        API_BASE_URL + "/applications/" + selectedApplication.id + "/decline",
        {
          method: "POST",
          headers: {
            Authorization: "Bearer " + token,
          },
        },
      );

      const result = await response.json();

      if (!response.ok) {
        throw new Error(result.detail || "Unable to decline application.");
      }

      setApprovalMessage(
        typeof result === "string"
          ? result
          : "Application declined successfully.",
      );
    } catch (error) {
      console.error("Decline error:", error);
      setApprovalMessage(error.message);
    } finally {
      setDeclining(false);
    }
  }

  async function downloadAuditPack(format) {
    const user = auth.currentUser;

    if (!user) {
      setApprovalMessage("Please sign in again.");
      return;
    }

    try {
      const token = await user.getIdToken();

      const response = await fetch(
        API_BASE_URL +
          "/applications/" +
          selectedApplication.id +
          "/audit-pack?format=" +
          format,
        {
          headers: {
            Authorization: "Bearer " + token,
          },
        },
      );

      if (!response.ok) {
        const result = await response.json();
        throw new Error(result.detail || "Could not download audit pack.");
      }

      // save the file the API sent back
      const url = URL.createObjectURL(await response.blob());
      const link = document.createElement("a");
      link.href = url;
      link.download = "audit-pack-" + selectedApplication.id + "." + format;
      link.click();
      URL.revokeObjectURL(url);
    } catch (error) {
      console.error("Audit pack error:", error);
      setApprovalMessage(error.message);
    }
  }

  function handleSearch(event) {
    event.preventDefault();

    const search = searchTerm.trim().toLowerCase();

    const matchingApplications = applications.filter((application) => {
      const applicantName = (application.applicantName || "").toLowerCase();

      return applicantName.includes(search);
    });

    matchingApplications.sort((a, b) => {
      return (a.applicantName || "").localeCompare(b.applicantName || "");
    });

    setFilteredApplications(matchingApplications);
  }

  function handleShowAll() {
    setSearchTerm("");

    const sortedApplications = [...applications].sort((a, b) => {
      return (a.applicantName || "").localeCompare(b.applicantName || "");
    });

    setFilteredApplications(applications);
  }

  useEffect(() => {
    const unsubscribe = onAuthStateChanged(auth, async (user) => {
      if (!user) {
        setApplications([]);
        setFilteredApplications([]);
        setLoading(false);
        return;
      }

      try {
        const tokenResult = await user.getIdTokenResult(true);
        const role = tokenResult.claims.role;
        setUserRole(role);
        let applicationsQuery;

        if (role === "underwriter") {
          applicationsQuery = collection(db, "applications");
        } else if (role === "broker") {
          applicationsQuery = query(
            collection(db, "applications"),
            where("assignedBrokerId", "==", user.uid),
          );
        } else {
          setApplications([]);
          setFilteredApplications([]);
          setLoading(false);
          return;
        }

        const snapshot = await getDocs(applicationsQuery);
        const applicationList = await Promise.all(
          snapshot.docs.map(async (document) => {
            const application = document.data();

            const userDocument = await getDoc(
              doc(db, "users", application.borrowerId),
            );

            const affordabilityDocument = await getDoc(
              doc(
                db,
                "applications",
                document.id,
                "agentLogs",
                "affordability",
              ),
            );

            const strategistDocument = await getDoc(
              doc(db, "applications", document.id, "agentLogs", "strategist"),
            );

            let affordability = {};
            if (affordabilityDocument.exists()) {
              affordability = affordabilityDocument.data();
            }

            let strategist = {};
            if (strategistDocument.exists()) {
              strategist = strategistDocument.data();
            }
            console.log("Strategist data:", strategist);

            let applicantName = "Unknown Applicant";
            if (userDocument.exists()) {
              applicantName = userDocument.data().name;
            }

            return {
              ...application,
              id: document.id,
              affordability: affordability,
              applicantName: applicantName,
              strategist: strategist,
            };
          }),
        );

        applicationList.sort((a, b) => {
          return (a.applicantName || "").localeCompare(b.applicantName || "");
        });
        setApplications(applicationList);
        setFilteredApplications(applicationList);
        console.log("Applications loaded:", applicationList);
        console.log(
          "AI strategist results:",
          applicationList.map((application) => {
            return {
              id: application.id,
              strategist: application.strategist,
            };
          }),
        );
      } catch (error) {
        console.error("Error loading applications:", error);
      } finally {
        setLoading(false);
      }
    });
    return unsubscribe;
  }, []);
  let aiCreditMemo = "AI credit memo not available.";

  if (selectedApplication) {
    let strategist = selectedApplication.strategist;

    if (strategist) {
      if (strategist.output && strategist.output.reasoning) {
        aiCreditMemo = strategist.output.reasoning;
      } else if (strategist.reasoning) {
        aiCreditMemo = strategist.reasoning;
      }
    }
  }

  // Values used in the application details popup
  let selectedProperty = {};
  let askingPrice = 0;
  let deposit = 0;
  let estimatedLoanAmount = 0;
  let estimatedLtv = "Pending";
  let annualGrossIncome = 0;
  let monthlyGrossIncome = 0;
  let outstandingDebts = 0;
  let mortgageRepayment = 0;
  let totalMonthlyRepayments = 0;
  let mlValuation = 0;
  let valuationDifference = 0;
  let valuationStatus = "Pending";
  let estimatedMonthlyDebtRepayment = 0;
  let dtiRatio = "Not available";
  let annualInterestRate = 3.43;

  if (selectedApplication) {
    if (selectedApplication.property) {
      selectedProperty = selectedApplication.property;
    }

    askingPrice = Number(selectedProperty.askingPrice) || 0;
    deposit = Number(selectedApplication.deposit) || 0;

    if (selectedApplication.affordability) {
      if (selectedApplication.affordability.output) {
        mortgageRepayment =
          Number(selectedApplication.affordability.output.monthly_repayment) ||
          0;
        totalMonthlyRepayments = mortgageRepayment;
      }
    }

    estimatedLoanAmount = askingPrice - deposit;

    if (estimatedLoanAmount < 0) {
      estimatedLoanAmount = 0;
    }

    if (askingPrice > 0) {
      estimatedLtv =
        ((estimatedLoanAmount / askingPrice) * 100).toFixed(2) + "%";
    }

    annualGrossIncome = Number(selectedApplication.income) || 0;
    monthlyGrossIncome = annualGrossIncome / 12;
    outstandingDebts = Number(selectedApplication.debts) || 0;

    // Use the application's interest rate if available. Otherwise use the prototype default of 3.43%.
    if (Number(selectedApplication.interestRate) > 0) {
      annualInterestRate = Number(selectedApplication.interestRate);
    }

    // Calculate monthly mortgage repayment
    const termYears = Number(selectedApplication.termYears) || 0;
    const monthlyInterestRate = annualInterestRate / 100 / 12;
    const numberOfPayments = termYears * 12;

    if (estimatedLoanAmount > 0 && numberOfPayments > 0) {
      if (monthlyInterestRate > 0) {
        const rateMultiplier = Math.pow(
          1 + monthlyInterestRate,
          numberOfPayments,
        );

        mortgageRepayment =
          (estimatedLoanAmount * (monthlyInterestRate * rateMultiplier)) /
          (rateMultiplier - 1);
      }
    }

    // Estimate monthly repayments on existing debts over 5 years
    estimatedMonthlyDebtRepayment = outstandingDebts / 60;

    // Calculate total monthly repayments
    totalMonthlyRepayments = mortgageRepayment + estimatedMonthlyDebtRepayment;

    // Calculate estimated DTI
    if (monthlyGrossIncome > 0) {
      dtiRatio =
        ((totalMonthlyRepayments / monthlyGrossIncome) * 100).toFixed(2) + "%";
    }

    mlValuation = Number(selectedApplication.mlValuation) || 0;

    if (mlValuation > 0 && askingPrice > 0) {
      valuationDifference = askingPrice - mlValuation;

      if (valuationDifference > 0) {
        valuationStatus = "Asking price above valuation";
      } else if (valuationDifference < 0) {
        valuationStatus = "Asking price below valuation";
      } else {
        valuationStatus = "In line with valuation";
      }
    }
  }

  let buttonText = "Approve";

  if (approving === true) {
    buttonText = "Approving...";
  }
  return (
    <main className="applications-page">
      <header className="page-header">
        <h2>Applications</h2>
        <p>Manage and review your mortgage applications</p>
      </header>

      {/* Application summary cards */}
      <section className="application-stats">
        <article className="stat-card">
          <h3>Processing</h3>
          <p>{processingCount}</p>
        </article>

        <article className="stat-card">
          <h3>Pending</h3>
          <p>{pendingCount}</p>
        </article>

        <article className="stat-card">
          <h3>AI Deliberated</h3>
          <p>{aiDeliberatedCount}</p>
        </article>

        <article className="stat-card">
          <h3>Approved</h3>
          <p>{approvedCount}</p>
        </article>
      </section>

      {/* Search and action buttons */}
      <section className="application-controls">
        <form className="search-form" onSubmit={handleSearch}>
          <label htmlFor="applicant-search">Search by name:</label>

          <input
            type="text"
            id="applicant-search"
            placeholder="Enter..."
            value={searchTerm}
            onChange={(event) => setSearchTerm(event.target.value)}
          />
          <button type="submit">Search</button>
          <button type="button" onClick={handleShowAll}>
            Show All
          </button>
        </form>
      </section>

      {/* Applications table*/}
      <section className="applications-table">
        <table>
          <thead>
            <tr>
              <th>Applicant</th>
              <th>Loan</th>
              <th>County</th>
              <th>LTV</th>
              <th>Risk</th>
              <th>Status</th>
              <th>Actions</th>
            </tr>
          </thead>

          <tbody>
            {loading && (
              <tr>
                <td colSpan="7">Loading applications...</td>
              </tr>
            )}

            {!loading && applications.length === 0 && (
              <tr>
                <td colSpan="7">No applications found.</td>
              </tr>
            )}

            {!loading &&
              filteredApplications.map((application) => (
                <tr key={application.id}>
                  <td>{application.applicantName}</td>{" "}
                  {/* All Applicants share the same name as all Borrower IDs are the same*/}
                  <td>
                    {application.property && application.property.askingPrice}
                  </td>
                  <td>{application.property && application.property.county}</td>
                  <td>{application.ltv || "N/A"}</td>
                  <td>{application.riskTier || "N/A"}</td>
                  <td>{application.status}</td>
                  <td>
                    <button
                      type="button"
                      onClick={() => setSelectedApplication(application)}
                    >
                      View
                    </button>
                  </td>
                </tr>
              ))}
          </tbody>
        </table>
      </section>

      {selectedApplication && (
        <section className="application-popup">
          <article className="popup-content">
            {/* Popup Header */}
            <header className="popup-header">
              <div>
                <p className="popup-eyebrow">LOAN FILE</p>
                <h2>{selectedApplication.applicantName}</h2>
                <p className="popup-reference">
                  Reference: {selectedApplication.id}
                </p>
              </div>

              <span className="popup-status">{selectedApplication.status}</span>
            </header>

            {/* Borrower and Property / Collateral */}
            <section className="popup-grid">
              <article className="popup-card">
                <h3>Borrower & Property</h3>

                <div className="popup-field">
                  <span>Applicant Name</span>
                  <strong>{selectedApplication.applicantName}</strong>
                </div>

                <div className="popup-field">
                  <span>County</span>
                  <strong>{selectedProperty.county || "Not provided"}</strong>
                </div>

                <div className="popup-field">
                  <span>Property Type</span>
                  <strong>{selectedProperty.type || "Not provided"}</strong>
                </div>

                <div className="popup-field">
                  <span>Floor Area</span>
                  <strong>
                    {selectedProperty.sizeSqm
                      ? selectedProperty.sizeSqm + " m²"
                      : "Not provided"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Bedrooms</span>
                  <strong>{selectedProperty.bedrooms || "Not provided"}</strong>
                </div>

                <div className="popup-field">
                  <span>BER Rating</span>
                  <strong>
                    {selectedProperty.berRating || "Not provided"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Estimated Loan Amount</span>
                  <strong>{formatEuro(estimatedLoanAmount)}</strong>
                </div>

                <div className="popup-field">
                  <span>Loan Term</span>
                  <strong>
                    {selectedApplication.termYears
                      ? selectedApplication.termYears + " years"
                      : "Not provided"}
                  </strong>
                </div>
              </article>

              <article className="popup-card">
                <h3>Collateral Assessment</h3>

                <div className="popup-field">
                  <span>Asking Price</span>
                  <strong>{formatEuro(askingPrice)}</strong>
                </div>

                <div className="popup-field">
                  <span>Deposit</span>
                  <strong>{formatEuro(deposit)}</strong>
                </div>

                <div className="popup-field">
                  <span>ML Valuation</span>
                  <strong>
                    {mlValuation > 0
                      ? formatEuro(mlValuation)
                      : "Not available"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Valuation Difference</span>
                  <strong>
                    {mlValuation > 0 && askingPrice > 0
                      ? formatEuro(valuationDifference)
                      : "Not available"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Estimated LTV</span>
                  <strong>{estimatedLtv}</strong>
                </div>

                <div className="popup-field">
                  <span>Valuation Status</span>
                  <strong>{valuationStatus}</strong>
                </div>
              </article>
            </section>

            {/* DTI Breakdown */}
            <section className="popup-card dti-card">
              <h3>DTI Breakdown</h3>

              <div className="dti-grid">
                <div className="popup-field">
                  <span>Annual Gross Income</span>
                  <strong>{formatEuro(annualGrossIncome)}</strong>
                </div>

                <div className="popup-field">
                  <span>Monthly Gross Income</span>
                  <strong>{formatEuro(monthlyGrossIncome)}</strong>
                </div>

                <div className="popup-field">
                  <span>Total Outstanding Debts</span>
                  <strong>{formatEuro(outstandingDebts)}</strong>
                </div>

                <div className="popup-field">
                  <span>Mortgage Repayment</span>
                  <strong>
                    {mortgageRepayment > 0
                      ? formatEuro(mortgageRepayment)
                      : "Not available"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Total Monthly Repayments</span>
                  <strong>
                    {totalMonthlyRepayments > 0
                      ? formatEuro(totalMonthlyRepayments)
                      : "Not available"}
                  </strong>
                </div>

                <div className="popup-field">
                  <span>Debt-to-Income Ratio (DTI)</span>
                  <strong>{dtiRatio}</strong>
                </div>
              </div>
            </section>

            {/* Underwriter Approval */}
            {userRole === "underwriter" && (
              <section className="approval-form">
                <h3>Underwriter Sign-Off</h3>

                <div className="ai-credit-memo">
                  <h4>AI-Generated Credit Memo</h4>

                  <p>
                    {selectedApplication.strategist &&
                    selectedApplication.strategist.output &&
                    selectedApplication.strategist.output.reasoning
                      ? selectedApplication.strategist.output.reasoning
                      : selectedApplication.strategist &&
                          selectedApplication.strategist.reasoning
                        ? selectedApplication.strategist.reasoning
                        : "AI credit memo not available."}
                  </p>
                </div>

                <label htmlFor="credit-memo">Credit Memo</label>
                <textarea
                  id="credit-memo"
                  value={creditMemo}
                  onChange={(event) => setCreditMemo(event.target.value)}
                  placeholder="Enter your reason for approving this application..."
                />

                <button
                  type="button"
                  onClick={handleApprove}
                  disabled={approving}
                >
                  {buttonText}
                </button>

                <button
                  type="button"
                  onClick={handleDecline}
                  disabled={declining || approving}
                >
                  {declining ? "Declining..." : "Decline"}
                </button>

                <button
                  type="button"
                  onClick={handleDecline}
                  disabled={declining || approving}
                >
                  {declining ? "Declining..." : "Decline"}
                </button>

                {selectedApplication.status === "Underwriter Approved" && (
                  <div className="audit-pack-buttons">
                    <h4>Audit Pack</h4>
                    <button
                      type="button"
                      onClick={() => downloadAuditPack("pdf")}
                    >
                      Download PDF
                    </button>
                    <button
                      type="button"
                      onClick={() => downloadAuditPack("csv")}
                    >
                      Download CSV
                    </button>
                  </div>
                )}

                <p>{approvalMessage}</p>
              </section>
            )}

            {/* Popup Actions */}
            <footer className="popup-footer">
              <button
                type="button"
                onClick={() => setSelectedApplication(null)}
              >
                Back to Pipeline
              </button>
            </footer>
          </article>
        </section>
      )}
    </main>
  );
}

export default Applications;
