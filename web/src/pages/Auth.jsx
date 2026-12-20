import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { signInWithEmailAndPassword, signOut } from "firebase/auth";
import { auth, db } from "../firebase";
import { doc, getDoc } from "firebase/firestore";

function Auth() {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);

  const navigate = useNavigate();

  async function handleSubmit(event) {
    event.preventDefault();
    setError("");
    setLoading(true);

    try {
      const userCredential = await signInWithEmailAndPassword(
        auth,
        email,
        password,
      );
      const userDocument = await getDoc(
        doc(db, "users", userCredential.user.uid),
      );

      // only brokers and underwriters can use the web portal
      if (!userDocument.exists()) {
        await signOut(auth);
        setError("Your account could not be verified.");
        return;
      }

      const userRole = userDocument.data().role;
      if (userRole !== "broker" && userRole !== "underwriter") {
        await signOut(auth);
        setError("Your account does not have permission to log in.");
        return;
      }

      navigate("/dashboard");
    } catch (error) {
      setError(error.message);
    } finally {
      setLoading(false);
    }
  }

  return (
    <main className="dashboard">
      <header className="dashboard-header">
        <h2>Agentic Lender</h2>
        <p>Portal for mortgage brokers and bank underwriters</p>
      </header>

      <section className="dashboard-grid">
        {/* About the portal */}
        <article className="dashboard-panel">
          <p className="popup-eyebrow">WELCOME</p>
          <h3>Manage your lending pipeline</h3>
          <p>
            Review applications, inspect the AI committee's reasoning and sign
            off loans on-chain, all in one place.
          </p>

          <div className="popup-field">
            <span>Origination pipeline</span>
            <strong>Brokers & Underwriters</strong>
          </div>
          <div className="popup-field">
            <span>AI deliberation console</span>
            <strong>Brokers & Underwriters</strong>
          </div>
          <div className="popup-field">
            <span>Stress-testing simulator</span>
            <strong>Underwriters</strong>
          </div>
          <div className="popup-field">
            <span>On-chain approval & audit packs</span>
            <strong>Underwriters</strong>
          </div>
        </article>

        {/* Sign in form */}
        <form className="approval-form" onSubmit={handleSubmit}>
          <p className="popup-eyebrow">WELCOME BACK</p>
          <h3>Sign In</h3>

          <label htmlFor="email">Email Address</label>
          <input
            id="email"
            type="email"
            value={email}
            onChange={(event) => setEmail(event.target.value)}
            required
          />

          <label htmlFor="password">Password</label>
          <input
            id="password"
            type="password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            minLength={6}
            required
          />

          {error && (
            <p className="assessment-error" role="alert">
              {error}
            </p>
          )}

          <button type="submit" disabled={loading}>
            {loading ? "Please wait..." : "Sign In"}
          </button>

          <p>Accounts are set up by your administrator.</p>
        </form>
      </section>
    </main>
  );
}

export default Auth;
