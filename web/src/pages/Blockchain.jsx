import { useState, useEffect } from "react";
import { auth, db } from "../firebase";
import { collection, onSnapshot, doc, getDoc, query, where } from "firebase/firestore";
import { onAuthStateChanged } from "firebase/auth";

function Blockchain() {
	const [selectedLoan, setSelectedLoan] = useState(null);
	const [loans, setLoans] = useState([]);
	const [loading, setLoading] = useState(true);
	const tokenisedLoans = loans.filter((loan) => {
		return loan.tokenId !== undefined && loan.tokenId !== null;
	}).length;
	const [copyMessage, setCopyMessage] = useState("");
	const [verificationMessage, setVerificationMessage] = useState("");
	const [verifying, setVerifying] = useState(false);
	const auditRecords = loans.filter((loan) => {return loan.auditHash !== "";}).length;
	
	
	useEffect(() => {
		let unsubscribeApplications = null;

		const unsubscribeAuth = onAuthStateChanged(auth, async (user) => {
			if (unsubscribeApplications) {
				unsubscribeApplications();
				unsubscribeApplications = null;
			}

			if (!user) {
				setLoans([]);
				setLoading(false);
				return;
			}

			setLoading(true);

			try {
				const tokenResult = await user.getIdTokenResult(true);
				const userRole = tokenResult.claims.role;

				let applicationsQuery;

				if (userRole === "underwriter") {
					applicationsQuery = collection(db, "applications");
				} else if (userRole === "broker") {
					applicationsQuery = query(
						collection(db, "applications"),
						where("assignedBrokerId", "==", user.uid)
					);
				} else {
					setLoans([]);
					setLoading(false);
					return;
				}

				unsubscribeApplications = onSnapshot(
					applicationsQuery,
					async (snapshot) => {
						try {
							const blockchainLoans = await Promise.all(
								snapshot.docs.map(async (document) => {
									const data = document.data();

									let borrowerName = "Unknown Borrower";

									if (data.borrowerId) {
										const borrowerDocument = await getDoc(
											doc(db, "users", data.borrowerId)
										);

										if (borrowerDocument.exists()) {
											borrowerName =
												borrowerDocument.data().name ||
												"Unknown Borrower";
										}
									}

									return {
										loan: document.id,
										borrowerName: borrowerName,
										borrowerId: data.borrowerId || "",
										aprBps: data.aprBps,
										termYears: data.termYears,
										amount: data.property && data.property.askingPrice
											? data.property.askingPrice
											: 0,
										status: data.status || "Unknown",
										tokenId: data.tokenId,
										txHash: data.txHash || "",
										auditHash: data.auditHash || "",
										auditTxHash: data.auditTxHash || "",
										auditRecord: data.auditRecord || "",
										updatedAt: data.updatedAt
											? data.updatedAt.toMillis()
											: 0
									};
								})
							);

							blockchainLoans.sort((a, b) => {
								return b.updatedAt - a.updatedAt;
							});

							setLoans(blockchainLoans);
							setLoading(false);

						} catch (error) {
							console.error("Error loading blockchain records:", error);
							setLoading(false);
						}
					},
					(error) => {
						console.error("Firestore listener error:", error);
						setLoading(false);
					}
				);

			} catch (error) {
				console.error("Error checking user role:", error);
				setLoading(false);
			}
		});

		return () => {
			unsubscribeAuth();

			if (unsubscribeApplications) {
				unsubscribeApplications();
			}
		};
	}, []);

	function handleCopyAuditHash() {
		navigator.clipboard.writeText(selectedLoan.auditHash)
			.then(() => {
				setCopyMessage("Audit hash copied successfully!");
			})
			.catch(() => {
				setCopyMessage("Unable to copy audit hash.");
			});
	}
	
	async function handleVerify() {
		if (!selectedLoan) {
			return;
		}

		setVerifying(true);
		setVerificationMessage("");

		try {
			const response = await fetch(
				"https://sd3agroupproject.onrender.com/applications/" +
				selectedLoan.loan + "/verify",
				{
					method: "GET"
				}
			);

			const result = await response.json();

			if (!response.ok) {
				throw new Error(
					result.detail || "Blockchain verification failed."
				);
			}

			if (typeof result === "string") {
				setVerificationMessage(result);
			} else if (result.match === true) {
				setVerificationMessage(
					"Verification successful! The audit record matches the blockchain."
				);
			} else if (result.match === false) {
				setVerificationMessage(
					"Verification failed! The audit record does not match the blockchain."
				);
			} else {
				setVerificationMessage("Unable to determine verification result.");
			}

		} catch (error) {
			console.error("Verification error:", error);
			setVerificationMessage(error.message);
		} finally {
			setVerifying(false);
		}
	}
	
	return (
		<main className="blockchain-page">
		  <header className="page-header">
			<h2>Blockchain</h2>
			<p>On-chain loan records and audit history</p>
		  </header>

		  <section className="blockchain-stats">
			<article className="stat-card">
			  <h3>Tokenised Loans</h3>
			  <p>{tokenisedLoans}</p>
			</article>

			<article className="stat-card">
			  <h3>Audit Records</h3>
			  <p>{auditRecords}</p>
			</article>

			<article className="stat-card">
			  <h3>Network</h3>
			  <p>Polygon Amoy</p>
			</article>
		  </section>

		<section className="blockchain-records">
			<h3>Recent blockchain records</h3>

			<table>
				<thead>
					<tr>
						<th>Borrower</th>
						<th>Amount</th>
						<th>Status</th>
						<th>Token ID</th>
						<th>Action</th>
					</tr>
				</thead>

				<tbody>
					{loading && (
						<tr key="loading">
							<td colSpan="5">Loading blockchain records...</td>
						</tr>
					)}

					{!loading && loans.length === 0 && (
						<tr key = "empty">
							<td colSpan="5">blockchain records found.</td>
						</tr>
					)}

					{!loading && loans.map((loan) => {
						let tokenIdDisplay;

						if (loan.tokenId !== undefined && loan.tokenId !== null) {
							tokenIdDisplay = "#" + loan.tokenId;
						} else {
							tokenIdDisplay = "Not minted";
						}

						return (
							<tr key={loan.loan}>
							<td>{loan.borrowerName}</td>
							<td>
								{new Intl.NumberFormat("en-IE", {
									style: "currency",
									currency: "EUR",
									maximumFractionDigits: 0
								}).format(loan.amount)}
							</td>
							<td>{loan.status}</td>
							<td>{tokenIdDisplay}</td>
							<td>
								<button type="button" onClick={() => setSelectedLoan(loan)}>View</button>
							</td>
						    </tr>
						);
					})}
				</tbody>
			</table>
		</section>

		{selectedLoan && (
			<section className="loan-popup">
				<article className="loan-popup-content">

					<header className="loan-popup-header">
						<h2>{selectedLoan.borrowerName}</h2>
						<p>Application ID: {selectedLoan.loan}</p>

						<button
							type="button"
							onClick={() => setSelectedLoan(null)}
						>
							Close
						</button>
					</header>

					<div className="loan-details-grid">
						<section className="loan-detail-card">
							<h3>Digital Loan Note</h3>
							<p>
								<strong>Amount:</strong>
								{new Intl.NumberFormat("en-IE", {
									style: "currency",
									currency: "EUR",
									maximumFractionDigits: 0
								}).format(selectedLoan.amount)}
							</p>
							<p>
								<strong>APR:</strong>
								{selectedLoan.aprBps !== undefined
									? (selectedLoan.aprBps / 100).toFixed(2) + "%"
									: "Not available"}
							</p>
							<p>
								<strong>Term:</strong>
								{selectedLoan.termYears
									? selectedLoan.termYears + " years"
									: "Not available"}
							</p>
							<p>
								<strong>Token ID:</strong>
								{selectedLoan.tokenId !== undefined &&
								selectedLoan.tokenId !== null
									? "#" + selectedLoan.tokenId
									: "Not minted"}
							</p>
							<p><strong>Status:</strong>{selectedLoan.status}</p>
						</section>

						<section className="loan-detail-card">
							<h3>Blockchain Record</h3>
							<p><strong>Network:</strong>Polygon Amoy</p>

							<p><strong>Transaction Hash:</strong></p>

							<p className="blockchain-hash">{selectedLoan.txHash || "Not available"}</p>

							<p><strong>Audit Transaction:</strong></p>

							<p className="blockchain-hash">{selectedLoan.auditTxHash || "Not available"}</p>
						</section>
					</div>

					<div className="audit-hash-section">
						{selectedLoan.auditHash && (
							<>
								<button type="button" onClick={handleCopyAuditHash}>Copy Audit Hash</button>
								{copyMessage !== "" && (
									<p className="copy-message">
										{copyMessage}
									</p>
								)}
							</>
						)}
						{selectedLoan.tokenId !== undefined && selectedLoan.tokenId !== null && (
							<>
								<button
									type="button"
									onClick={handleVerify}
									disabled={verifying}
								>
									{verifying ? "Verifying..." : "Verify Blockchain Record"}
								</button>

								{verificationMessage !== "" && (
									<p className="copy-message">{verificationMessage}</p>
								)}
							</>
						)}
					</div>
				</article>
			</section>
		)}
		</main>
	  );
}

export default Blockchain;