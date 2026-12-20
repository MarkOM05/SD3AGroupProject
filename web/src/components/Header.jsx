import { NavLink, Link, useNavigate } from "react-router-dom";
import { signOut, onAuthStateChanged } from "firebase/auth";
import { auth, db } from "../firebase";
import { useEffect, useState } from "react";
import { doc, getDoc } from "firebase/firestore";

function Header() {
	const navigate = useNavigate();
	const [userRole, setUserRole] = useState("");
	useEffect(() => {
		const unsubscribe = onAuthStateChanged(auth, async (user) => {
			if (user) {
				try {
					const userDocument = await getDoc(
						doc(db, "users", user.uid)
					);

					if (userDocument.exists()) {
						setUserRole(userDocument.data().role);
					}
				} catch (error) {
					console.log("Error checking user role:", error);
				}
			} else {
				setUserRole("");
			}
		});

		return unsubscribe;
	}, []);

	async function handleSignOut() {
		try {
		  await signOut(auth);
		  navigate("/auth");
		} catch (error) {
		  console.log("Error signing out:", error);
		}
	}

  return (
    <header className="main-header">

      <Link to="/dashboard" className="site-logo">
        Agentic Lender
      </Link>

      <nav className="main-navigation">
        <ul id="navigation">
			<li><NavLink to="/dashboard">Dashboard</NavLink></li>
			<li><NavLink to="/applications">Applications</NavLink></li>
			<li><NavLink to="/ai-analysis">AI Analysis</NavLink></li>
			<li><NavLink to="/blockchain">Blockchain</NavLink></li>
			<li><NavLink to="/messages">Messages</NavLink></li>
			{userRole === "underwriter" && (
				<li>
					<NavLink to="/macro-stress-testing">
						Stress Testing
					</NavLink>
				</li>
			)}
        </ul>
      </nav>

      <nav className="authentication-navigation">
        <ul id="authentication">
          <li>
            <button id="SignOutBtn" onClick={handleSignOut}>
              Sign Out
            </button>
          </li>
        </ul>
      </nav>

    </header>
  );
}

export default Header;