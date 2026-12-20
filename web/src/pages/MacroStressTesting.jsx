import { useState } from "react";
import { auth } from "../firebase";
const API_BASE_URL = "https://sd3agroupproject.onrender.com";

function MacroStressTesting() {
    const [rateShockBps, setRateShockBps] = useState(200);
    const [priceDropPercent, setPriceDropPercent] = useState(10);
    const [loading, setLoading] = useState(false);
    const [errorMessage, setErrorMessage] = useState("");
    const [results, setResults] = useState(null);
	
	async function handleRunStressTest() {
		setLoading(true);
		setErrorMessage("");
		setResults(null);

		try {
			const user = auth.currentUser;

			if (!user) {
				throw new Error("Please sign in again.");
			}

			if (
				rateShockBps < 100 ||
				rateShockBps > 300 ||
				priceDropPercent < 0 ||
				priceDropPercent >= 100 ||
				rateShockBps === "" ||
				priceDropPercent === ""
			) {
				throw new Error("Please enter valid stress-test values.");
			}

			const token = await user.getIdToken();

			const response = await fetch(API_BASE_URL + "/stress-test", {
				method: "POST",
				headers: {
					"Content-Type": "application/json",
					"Authorization": "Bearer " + token
				},
				body: JSON.stringify({
					rateShockBps: Number(rateShockBps),
					priceDropPercent: Number(priceDropPercent)
				})
			});

			const result = await response.json();

			if (!response.ok) {
				throw new Error(
					result.detail || "Unable to run stress test."
				);
			}

			setResults(result);

		} catch (error) {
			console.error("Stress test error:", error);
			setErrorMessage(error.message);
		} finally {
			setLoading(false);
		}
	}

    return (
        <main className="macro-stress-page">
            <header className="page-header">
                <h2>Macro Stress Testing</h2>
                <p>
                    Test how changes in interest rates and property
                    valuations affect the active loan portfolio.
                </p>
            </header>

            <section className="stress-test-controls">
                <h3>Stress Scenario</h3>

                <label htmlFor="rate-shock">
                    Interest Rate Shock (basis points)
                </label>

                <input
                    id="rate-shock"
                    type="number"
                    min="100"
                    max="300"
                    value={rateShockBps}
                    onChange={(event) =>
                        setRateShockBps(event.target.value)
                    }
                />

                <label htmlFor="price-drop">
                    Property Price Drop (%)
                </label>

                <input
                    id="price-drop"
                    type="number"
                    min="0"
                    max="99.99"
                    step="0.01"
                    value={priceDropPercent}
                    onChange={(event) =>
                        setPriceDropPercent(event.target.value)
                    }
                />

                <button type="button"
					onClick={handleRunStressTest}
					disabled={loading}>
					{loading ? "Running Stress Test..." : "Run Stress Test"}
                </button>
				{errorMessage && (
					<p className="error-message">{errorMessage}</p>
				)}
            </section>
            {results && (
                <section className="stress-test-results">
                    <h3>Stress Test Results</h3>

                    <div className="stress-summary">
                        <article>
                            <h4>Active Applications</h4>
                            <p>{results.activeApplications}</p>
                        </article>

                        <article>
                            <h4>Applications Tested</h4>
                            <p>{results.testedApplications}</p>
                        </article>

                        <article>
                            <h4>Applications Failing</h4>
                            <p>{results.failing.length}</p>
                        </article>

                        <article>
                            <h4>Applications Excluded</h4>
                            <p>{results.excluded.length}</p>
                        </article>
                    </div>

                    <h3>Portfolio Before Stress</h3>
                    <pre>{JSON.stringify(results.before, null, 2)}</pre>

                    <h3>Portfolio After Stress</h3>
                    <pre>{JSON.stringify(results.after, null, 2)}</pre>

                    <h3>Applications Failing After Stress</h3>

                    {results.failing.length > 0 ? (
                        <ul>
                            {results.failing.map((application) => (
                                <li key={application.applicationId}>
                                    Application: {application.applicationId}
                                    {" — "}
                                    Result: {application.result}
                                </li>
                            ))}
                        </ul>
                    ) : (
                        <p>No applications failed under this scenario.</p>
                    )}

                    <h3>Excluded Applications</h3>

                    {results.excluded.length > 0 ? (
                        <ul>
                            {results.excluded.map((applicationId) => (
                                <li key={applicationId}>
                                    {applicationId}
                                </li>
                            ))}
                        </ul>
                    ) : (
                        <p>No applications were excluded.</p>
                    )}
                </section>
            )}
        </main>
    );
}

export default MacroStressTesting;