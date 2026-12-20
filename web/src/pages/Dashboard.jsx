import { auth, db } from "../firebase";
import { useState, useEffect } from "react";
import { collection, getDocs, query, where, doc, getDoc } from "firebase/firestore";

function Dashboard() {
	const [userName, setUserName] = useState("");
	const [userRole, setUserRole] = useState("");
	const [applications, setApplications] = useState([]);
	const [loadingApplications, setLoadingApplications] = useState(true);

	useEffect(() => {
	  const unsubscribe = auth.onAuthStateChanged((user) => {
		if (user) {
			setUserName(user.displayName || user.email);
			console.log("Firebase user:", user.email);
			user.getIdTokenResult(true).then((result) => {
				console.log("Firebase claims:", result.claims);
				console.log("Role claim:", result.claims.role);
				console.log("Current user UID:", user.uid);
				console.log("Current project:", db.app.options.projectId);
				if (result.claims.role) {
				  setUserRole(result.claims.role);
				} else {
				  setUserRole("unknown");
				}
			  });
		} else {
		  setUserName("User");
		  setUserRole("");
		}
	  });

	  return unsubscribe;
	}, []);
	useEffect(() => {
	  async function loadApplications() {
		const currentUser = auth.currentUser;

		if (!currentUser || !userRole) {
		  return;
		}

		try {
			const userDocument = await getDoc(doc(db, "users", currentUser.uid));

			console.log("Can read own user document:", userDocument.exists());

			let applicationsQuery;

			if (userRole === "underwriter") {
				applicationsQuery = collection(db, "applications");
			} else if (userRole === "broker") {
				applicationsQuery = query(
				collection(db, "applications"),
				where("assignedBrokerId", "==", currentUser.uid)
				);
			} else {
				setApplications([]);
				setLoadingApplications(false);
				return;
			}

			const snapshot = await getDocs(applicationsQuery);

			const applicationList = snapshot.docs.map((document) => ({
				...document.data(),
				id: document.id
			}));

			setApplications(applicationList);
		} catch (error) {
		  console.error("Error loading applications:", error);
		} finally {
		  setLoadingApplications(false);
		}
	  }

	  loadApplications();
	}, [userRole]);
	
	const processingCount = applications.filter((application) => {
		const status = (application.status || "").toLowerCase();

		return status === "submitted" ||
			   status === "approving" ||
			   status === "needs manual review";
	}).length;

	const pendingCount = applications.filter((application) => {
		return (application.status || "").toLowerCase() === "applied";
	}).length;

	const aiDeliberatedCount = applications.filter((application) => {
		return (application.status || "").toLowerCase() === "ai deliberated";
	}).length;

	const approvedCount = applications.filter((application) => {
		const status = (application.status || "").toLowerCase();

		return status === "underwriter approved" ||
			   status === "funded";
	}).length;
	
  return (
    <main className="dashboard">
      <header className="dashboard-header">
        <h2>Welcome, {userName}!</h2>
        <p>Here is an overview of your {userRole} lending pipeline.</p>
		{/*<p>Your role: {userRole}</p> Test*/}
      </header>

    <section className="stats-container">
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

    
	<section className="dashboard-grid">
		<article className="dashboard-panel">
			<h3>Loan Applications</h3>
			{loadingApplications && <p>Loading applications...</p>}

			{!loadingApplications && applications.length === 0 && (
				<p>No applications found.</p>
			)}
			<p>
				View your current mortgage applications, monitor their
				progress and keep track of important application details.
			</p>
			<a href="/applications">View Applications</a>
		</article>

		<article className="dashboard-panel">
			<h3>AI Committee</h3>
			<p>
				Explore AI-assisted loan assessments, risk indicators
				and recommendations to support lending decisions.
			</p>
			<a href="/ai-analysis">View AI Analysis</a>
		</article>

		<article className="dashboard-panel">
			<h3>Stress Testing</h3>
			<p>
				Explore how changes in interest rates and property values
				could affect the mortgage portfolio and identify potential
				lending risks.
			</p>
			<a href="/macro-stress-testing">View Stress Testing</a>
		</article>

		<article className="dashboard-panel">
			<h3>Blockchain</h3>
			<p>
				Discover how blockchain supports secure, transparent
				and traceable records throughout the lending process.
			</p>
			<a href="/blockchain">View Blockchain</a>
		</article>

	</section>


    </main>
  );
}

export default Dashboard;