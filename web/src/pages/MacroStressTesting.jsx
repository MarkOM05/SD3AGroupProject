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

    
	function formatValue(value) {
		if (typeof value === "number") {
			return value.toLocaleString("en-IE", {
				maximumFractionDigits: 2
			});
		}

		if (value === null || value === undefined) {
			return "Not available";
		}

		if (typeof value === "object") {
			return Object.entries(value).map(([key, amount]) => {
				return key + ": " + formatValue(amount);
			}).join(" | ");
		}

		return String(value);
	}


    function formatLabel(value) {
        return value
            .replace(/([A-Z])/g, " $1")
            .replace(/^./, function (letter) {
                return letter.toUpperCase();
            });
    }

    function renderPortfolio(data) {
        if (!data) {
            return <p>No portfolio data available.</p>;
        }

        return (
            <div className="portfolio-grid">
                {Object.entries(data).map(([key, value]) => (
                    <article className="portfolio-metric" key={key}>
                        <span>{formatLabel(key)}</span>
                        <strong>{formatValue(value)}</strong>
                    </article>
                ))}
            </div>
        );
    }

    return (
        <main className="macro-stress-page">
            <header className="stress-page-header">
                <div>
                    <h2>Macro Stress Testing</h2>
                    <p>
                        Assess how interest rate increases and property
                        market declines could affect your active loan portfolio.
                    </p>
                </div>
            </header>

            <section className="stress-test-controls">
                <div className="section-heading">
                    <div>
                        <span className="stress-eyebrow">SCENARIO CONFIGURATION</span>
                        <h3>Build a Stress Scenario</h3>
                    </div>
                </div>

                <div className="stress-input-grid">
                    <div className="stress-input-group">
                        <label htmlFor="rate-shock">
                            Interest Rate Shock
                        </label>
                        <div className="input-with-unit">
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
                            <span>Basis points</span>
                        </div>
                        <small>Enter a value between 100 and 300.</small>
                    </div>

                    <div className="stress-input-group">
                        <label htmlFor="price-drop">
                            Property Price Drop
                        </label>
                        <div className="input-with-unit">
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
                            <span>%</span>
                        </div>
                        <small>Enter a percentage below 100%.</small>
                    </div>
                </div>

                <button
                    className="run-stress-button"
                    type="button"
                    onClick={handleRunStressTest}
                    disabled={loading}
                >
                    {loading ? "Running Analysis..." : "Run Stress Test"}
                </button>

                {errorMessage && (
                    <p className="error-message">{errorMessage}</p>
                )}
            </section>

            {results && (
                <section className="stress-test-results">
                    <div className="results-heading">
                        <div>
                            <span className="stress-eyebrow">ANALYSIS COMPLETE</span>
                            <h3>Portfolio Impact Overview</h3>
                            <p>
                                Results from the selected economic stress scenario.
                            </p>
                        </div>
                        <span className="results-status">Results Available</span>
                    </div>

                    <div className="stress-summary">
                        <article className="summary-card">
                            <span>Active Applications</span>
                            <strong>{results.activeApplications}</strong>
                            <small>Total active portfolio</small>
                        </article>

                        <article className="summary-card">
                            <span>Applications Tested</span>
                            <strong>{results.testedApplications}</strong>
                            <small>Successfully assessed</small>
                        </article>

                        <article className="summary-card summary-warning">
                            <span>Applications Failing</span>
                            <strong>{results.failing.length}</strong>
                            <small>Require further review</small>
                        </article>

                        <article className="summary-card">
                            <span>Applications Excluded</span>
                            <strong>{results.excluded.length}</strong>
                            <small>Incomplete application data</small>
                        </article>
                    </div>

                    <div className="scenario-banner">
                        <div>
                            <span>Interest rate increase</span>
                            <strong>+{rateShockBps} bps</strong>
                        </div>
                        <div>
                            <span>Property price decrease</span>
                            <strong>-{priceDropPercent}%</strong>
                        </div>
                    </div>

                    <div className="portfolio-comparison">
                        <article className="portfolio-panel">
                            <h4>Portfolio Before Stress</h4>
                            <p>Original portfolio position</p>
                            {renderPortfolio(results.before)}
                        </article>

                        <article className="portfolio-panel">
                            <h4>Portfolio After Stress</h4>
                            <p>Position under the selected scenario</p>
                            {renderPortfolio(results.after)}
                        </article>
                    </div>

                    <div className="applications-panel">
                        <div className="panel-heading">
                            <div>
                                <h4>Applications Requiring Attention</h4>
                                <p>Applications that no longer pass after stress testing.</p>
                            </div>
                            <span className="count-pill">
                                {results.failing.length} flagged
                            </span>
                        </div>

                        {results.failing.length > 0 ? (
                            <div className="stress-table-wrapper">
                                <table className="stress-table">
                                    <thead>
                                        <tr>
                                            <th>Application ID</th>
                                            <th>Result</th>
                                        </tr>
                                    </thead>
                                    <tbody>
                                        {results.failing.map((application) => (
                                            <tr key={application.applicationId}>
                                                <td>{application.applicationId}</td>
                                                <td>
                                                    <span className="failure-label">
                                                        {application.result}
                                                    </span>
                                                </td>
                                            </tr>
                                        ))}
                                    </tbody>
                                </table>
                            </div>
                        ) : (
                            <p className="empty-results">
                                No applications failed under this scenario.
                            </p>
                        )}
                    </div>

                    <div className="applications-panel excluded-panel">
                        <div className="panel-heading">
                            <div>
                                <h4>Excluded Applications</h4>
                                <p>Applications missing figures required for testing.</p>
                            </div>
                            <span className="count-pill">
                                {results.excluded.length} excluded
                            </span>
                        </div>

                        {results.excluded.length > 0 ? (
                            <ul className="excluded-list">
                                {results.excluded.map((applicationId) => (
                                    <li key={applicationId}>
                                        {applicationId}
                                    </li>
                                ))}
                            </ul>
                        ) : (
                            <p className="empty-results">
                                No applications were excluded.
                            </p>
                        )}
                    </div>
                </section>
            )}
        </main>
    );
}

export default MacroStressTesting;