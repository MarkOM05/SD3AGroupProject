import { useState, useEffect } from "react";
import { auth, db } from "../firebase";
import {collection, getDocs, query, where, doc, getDoc} from "firebase/firestore";
import { onAuthStateChanged } from "firebase/auth";

// Format amounts as euros
function formatEuro(value) {
    return new Intl.NumberFormat("en-IE", {
        style: "currency",
        currency: "EUR",
        maximumFractionDigits: 0
    }).format(value);
}

// Display individual affordability checks
function AffordabilityChecks({ reasons }) {
    if (!reasons || reasons.length === 0) {
        return <p>No individual assessment checks were returned.</p>;
    }

    return (
        <div className="assessment-checks">
            {reasons.map((reason, index) => {
                let passed = reason.startsWith("PASS:");
                let failed = reason.startsWith("FAIL:");
                return (
                    <div className="assessment-check" key={index}>
                        <div>
                            <strong>{passed ? "Passed" : failed ? "Failed" : "Information"}</strong>
                            <p>{reason.replace("PASS:", "").replace("FAIL:", "").trim()}</p>
                        </div>

                        <span className={passed ? "check-pass" : failed ? "check-fail" : "check-pending"}>
                            {passed ? "PASS" : failed ? "FAIL" : "INFO"}
                        </span>
                    </div>
                );
            })}
        </div>
    );
}

function AIAnalysis() {
    const [applications, setApplications] = useState([]);
    const [selectedApplicationId, setSelectedApplicationId] = useState("");
    const [loading, setLoading] = useState(true);
    const [errorMessage, setErrorMessage] = useState("");

    // Load applications from Firestore
    useEffect(() => {
        const unsubscribe = onAuthStateChanged(auth, async (user) => {
            if (!user) {
                setApplications([]);
                setSelectedApplicationId("");
                setLoading(false);
                return;
            }

            try {
                const tokenResult = await user.getIdTokenResult(true);
                const role = tokenResult.claims.role;

                let applicationsQuery;

                if (role === "underwriter") {
                    applicationsQuery = collection(db, "applications");
                } else if (role === "broker") {
                    applicationsQuery = query(
                        collection(db, "applications"),
                        where("brokerId", "==", user.uid)
                    );
                } else {
                    setApplications([]);
                    setLoading(false);
                    return;
                }

                const snapshot = await getDocs(applicationsQuery);
                const applicationList = await Promise.all(
                    snapshot.docs.map(async (document) => {
						const application = document.data();
                        const agentLogsSnapshot = await getDocs(
							collection(db, "applications", document.id, "agentLogs")
						);

						const agentLogs = {};

						agentLogsSnapshot.forEach((agentDocument) => {
							agentLogs[agentDocument.id] = agentDocument.data();
						});
						
						if (document.id === "hwAIfQ53JkBpIXkLt03A") {
							console.log("AGENT LOGS JSON:");
							console.log("FIELD NAMES:", Object.keys(application));
							console.log("AGENT LOGS EXISTS:", Object.hasOwn(application, "agentLogs"));
							console.log("FULL DOCUMENT:", JSON.stringify(application, null, 2));
						}

                        let applicantName = "Unknown Applicant";

                        if (application.borrowerId) {
                            const userDocument = await getDoc(
                                doc(db, "users", application.borrowerId)
                            );

                            if (userDocument.exists()) {
                                applicantName = userDocument.data().name;
                            }
                        }
                        return {
                            ...application,
                            id: document.id,
                            applicantName: applicantName,
							agentLogs: agentLogs
                        };
                    })
                );


console.log("Loaded application IDs:", applicationList.map((application) => application.id));
                setApplications(applicationList);
				console.table(applicationList.map((application) => ({
    id: application.id,
    applicant: application.applicantName,
    hasAgentLogs: Boolean(application.agentLogs),
    agentLogNames: application.agentLogs
        ? Object.keys(application.agentLogs).join(", ")
        : "None"
})));

                if (applicationList.length > 0) {
                    setSelectedApplicationId(applicationList[0].id);
                }
            } catch (error) {
                console.error("Error loading AI Analysis applications:", error);
                setErrorMessage("Unable to load applications.");
            } finally {
                setLoading(false);
            }
        });
        return unsubscribe;
    }, []);

    // Find the currently selected application
    let selectedApplication = null;

    applications.forEach((application) => {
        if (application.id === selectedApplicationId) {
            selectedApplication = application;
        }
    });
	
	// Get saved AI results from the selected application
	let aiDecision = "Not available";
	let creditMemo = "No credit memo available.";
	let valuation = 0;
	let ltv = "Not available";
	let ltvBand = "Not available";
	let affordabilityResult = null;
	let strategistResult = null;
	let valuationResult = null;
	let marketResult = null;
	let marketReasons = [];

	if (selectedApplication && selectedApplication.agentLogs) {
		affordabilityResult = selectedApplication.agentLogs.affordability;
		console.log("Selected application:", selectedApplication);
		console.log("Agent logs:", selectedApplication.agentLogs);
		console.log("Affordability result:", selectedApplication.agentLogs.affordability);
		strategistResult = selectedApplication.agentLogs.strategist;
		valuationResult = selectedApplication.agentLogs.valuation;
		marketResult = selectedApplication.agentLogs.market;

		if (marketResult) {
			if (marketResult.reasons) {
				marketReasons = marketResult.reasons;
			} else if (marketResult.output && marketResult.output.reasons) {
				marketReasons = marketResult.output.reasons;
			}
		}
	}

	if (selectedApplication) {
		aiDecision = selectedApplication.agentDecision || "Not available";
		creditMemo = selectedApplication.creditMemo || "No credit memo available.";
		valuation = Number(selectedApplication.mlValuation) || 0;
		ltv = selectedApplication.ltv;
		ltvBand = selectedApplication.ltvBand || "Not available";
	}

    return (
        <main className="ai-analysis-page">
            <header className="page-header">
                <h2>AI Analysis</h2>
                <p>Review AI assessments and lending recommendations</p>
            </header>

            {loading && <p>Loading applications...</p>}

            {errorMessage && <p>{errorMessage}</p>}

            {!loading && applications.length === 0 && (
                <p>No applications are available for AI analysis.</p>
            )}

            {!loading && applications.length > 0 && (
                <>
                    <section className="analysis-selection">
                        <label htmlFor="application-select">
                            Select Applicant
                        </label>

                        <select
                            id="application-select"
                            value={selectedApplicationId}
                            onChange={(event) =>
                                setSelectedApplicationId(event.target.value)
                            }
                        >
                            <option value="">Select an applicant</option>

                            {applications.map((application) => (
                                <option
                                    key={application.id}
                                    value={application.id}
                                >
                                    {application.applicantName}
                                </option>
                            ))}
                        </select>
                    </section>

                    {selectedApplication && (
                        <>
                            <section className="final-decision">
                                <header className="decision-header">
                                    <div>
                                        <h3>
                                            AI Deliberation: {selectedApplication.applicantName}
                                        </h3>
                                        <p>Reference: {selectedApplication.id}</p>
                                    </div>

                                    <button type="button"
										disabled={creditMemo === "No credit memo available."}
										onClick={() => {
											alert(creditMemo);
										}}>
										Credit Memo
                                    </button>
                                </header>

                                <div className="decision-result">
                                    <h3>Final Decision: {aiDecision}</h3>
									<p>
										Application status: {selectedApplication.status || "Not available"}
									</p>
                                </div>
                            </section>

                            <section className="agent-results">

								{/*affordability Agent*/}
								<article className="agent-row">
									<div className="agent-content">
										<h3>Affordability Agent</h3>
										{affordabilityResult && affordabilityResult.output ? (
											<div className="assessment-summary">
												<div className="assessment-topline">
													<h4>Affordability Assessment</h4>
													<span className={
														affordabilityResult.output.decision === "PASS"
															? "check-pass"
															: "check-fail"
													}>
														{affordabilityResult.output.decision}
													</span>
												</div>
												<div className="assessment-metrics">
													<div>
														<span>Loan amount</span>
														<strong>
															{formatEuro(affordabilityResult.output.loan)}
														</strong>
													</div>
													<div>
														<span>Monthly repayment</span>
														<strong>
															{formatEuro(affordabilityResult.output.monthly_repayment)}
														</strong>
													</div>
													<div>
														<span>Stressed repayment</span>
														<strong>
															{formatEuro(affordabilityResult.output.stressed_repayment)}
														</strong>
													</div>
													<div>
														<span>Confidence</span>
														<strong>
															{(affordabilityResult.confidence * 100).toFixed(0)}%
														</strong>
													</div>
												</div>

												<h4>Assessment checks</h4>

												<AffordabilityChecks
													reasons={affordabilityResult.output.reasons}
												/>
											</div>
										) : (
											<p>No saved affordability assessment available.</p>
										)}
									</div>

									<strong className="agent-pending">
										{affordabilityResult && affordabilityResult.output
											? affordabilityResult.output.decision
											: "Not available"}
									</strong>
								</article>

                                {/* Market & Macro Agent */}
								<article className="agent-row">
									<div className="agent-content">
										<h3>Market & Macro Agent</h3>

										{marketReasons.length > 0 ? (
											<ul>
												{marketReasons.map((reason, index) => (
													<li key={index}>{reason}</li>
												))}
											</ul>
										) : (
											<p>No market assessment available.</p>
										)}
									</div>

									<strong className="agent-complete">Complete</strong>
								</article>

                                {/* Valuation Agent */}
								<article className="agent-row">
									<div className="agent-content">
										<h3>Valuation Agent</h3>

										<div className="valuation-summary">
											<span>Estimated property value</span>
											<strong>
												{valuation > 0 ? formatEuro(valuation) : "Not available"}
											</strong>
										</div>

										<p>
											Asking price: {formatEuro(
												Number(selectedApplication.property && selectedApplication.property.askingPrice) || 0
											)}
										</p>
									</div>

									<strong className="agent-pending">
										{valuation > 0 ? "Complete" : "Not available"}
									</strong>
								</article>

                                {/* Underwriting Strategist */}
								<article className="agent-row">
									<div className="agent-content">
										<h3>Underwriting Strategist</h3>

										{strategistResult ? (
											<>
												<p>
													<strong>Decision:</strong>{" "}
													{strategistResult.output.decision}
												</p>

												<p>
													<strong>Confidence:</strong>{" "}
													{strategistResult.output.confidence}
												</p>

												<p>
													<strong>Reasoning:</strong>{" "}
													{strategistResult.output.reasoning}
												</p>
											</>
										) : (<p>No underwriting assessment available.</p>)}
									</div>
									<strong className="agent-complete">Complete</strong>
								</article>

                            </section>

                            <section className="agent-reasoning">
                                <h3>Agent Reasoning</h3>
                                {creditMemo !== "No credit memo available." ? (
									<p>{creditMemo}</p>
								) : (<p>No saved agent reasoning is available.</p>)}
                            </section>
                        </>
                    )}
                </>
            )}
        </main>
    );
}

export default AIAnalysis;