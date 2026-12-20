import { useState, useEffect } from "react";
import { auth, db } from "../firebase";
import { onAuthStateChanged } from "firebase/auth";
import {
    collection,
    query,
    where,
    onSnapshot
} from "firebase/firestore";

function Messages() {
    const [conversations, setConversations] = useState([]);
    const [loading, setLoading] = useState(true);
    const [userRole, setUserRole] = useState("");
    const [errorMessage, setErrorMessage] = useState("");

    useEffect(() => {
        let unsubscribeConversations = null;

        const unsubscribeAuth = onAuthStateChanged(auth, async (user) => {
            if (unsubscribeConversations) {
                unsubscribeConversations();
                unsubscribeConversations = null;
            }

            if (!user) {
                setConversations([]);
                setLoading(false);
                return;
            }

            try {
                const tokenResult = await user.getIdTokenResult(true);
                const role = tokenResult.claims.role;

                setUserRole(role);

                if (role !== "broker" && role !== "underwriter") {
                    setConversations([]);
                    setErrorMessage("You do not have permission to access messages.");
                    setLoading(false);
                    return;
                }

                const conversationsQuery = query(
                    collection(db, "conversations"),
                    where("participants", "array-contains", user.uid)
                );

                unsubscribeConversations = onSnapshot(
                    conversationsQuery,
                    (snapshot) => {
                        const conversationList = snapshot.docs.map((document) => {
                            return {
                                id: document.id,
                                ...document.data()
                            };
                        });

                        conversationList.sort((a, b) => {
                            const dateA = a.lastMessageAt
                                ? a.lastMessageAt.toMillis()
                                : 0;

                            const dateB = b.lastMessageAt
                                ? b.lastMessageAt.toMillis()
                                : 0;

                            return dateB - dateA;
                        });

                        setConversations(conversationList);
                        setErrorMessage("");
                        setLoading(false);
                    },
                    (error) => {
                        console.error("Conversation loading error:", error);
                        setErrorMessage("Unable to load conversations.");
                        setLoading(false);
                    }
                );

            } catch (error) {
                console.error("Messaging error:", error);
                setErrorMessage("Unable to access messaging.");
                setLoading(false);
            }
        });

        return () => {
            unsubscribeAuth();

            if (unsubscribeConversations) {
                unsubscribeConversations();
            }
        };
    }, []);

    return (
        <main className="applications-page">
            <header className="page-header">
                <h2>Messages</h2>
                <p>
                    Communicate with applicants about their mortgage applications.
                </p>
            </header>

            <section className="applications-table">
                {loading && <p>Loading conversations...</p>}

                {errorMessage && <p className="error-message">{errorMessage}</p>}

                {!loading && !errorMessage && conversations.length === 0 && (
                    <p>No conversations found.</p>
                )}

                {!loading && conversations.length > 0 && (
                    <table>
                        <thead>
                            <tr>
                                <th>Application ID</th>
                                <th>Last Message</th>
                                <th>Last Updated</th>
                            </tr>
                        </thead>

                        <tbody>
                            {conversations.map((conversation) => (
                                <tr key={conversation.id}>
                                    <td>{conversation.applicationID}</td>
                                    <td>{conversation.lastMessage || "No messages yet"}</td>
                                    <td>
                                        {conversation.lastMessageAt
                                            ? conversation.lastMessageAt.toDate().toLocaleString()
                                            : "No date available"}
                                    </td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                )}
            </section>
        </main>
    );
}

export default Messages;