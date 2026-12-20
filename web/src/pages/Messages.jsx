import { useState, useEffect } from "react";
import { auth, db } from "../firebase";
import { onAuthStateChanged } from "firebase/auth";
import {
    collection,
    query,
    where,
    onSnapshot,
    orderBy,
    addDoc,
    doc,
    getDoc,
    getDocs,
    setDoc,
    updateDoc,
    serverTimestamp
} from "firebase/firestore";


function Messages() {
    const [conversations, setConversations] = useState([]);
    const [applicants, setApplicants] = useState([]);
    const [selectedConversation, setSelectedConversation] = useState(null);
    const [messages, setMessages] = useState([]);
    const [newMessage, setNewMessage] = useState("");
    const [loading, setLoading] = useState(true);
    const [messageLoading, setMessageLoading] = useState(false);
    const [user, setUser] = useState(null);
    const [userRole, setUserRole] = useState("");
    const [errorMessage, setErrorMessage] = useState("");
    const [searchTerm, setSearchTerm] = useState("");

    // Load the staff member and their applicants.
    useEffect(() => {
        let unsubscribeConversations = null;

        const unsubscribeAuth = onAuthStateChanged(auth, async (currentUser) => {
            if (unsubscribeConversations) {
                unsubscribeConversations();
                unsubscribeConversations = null;
            }

            setUser(currentUser);
            setConversations([]);
            setApplicants([]);
            setSelectedConversation(null);
            setMessages([]);
            setLoading(true);
            setErrorMessage("");

            if (!currentUser) {
                setLoading(false);
                return;
            }

            try {
                const tokenResult = await currentUser.getIdTokenResult(true);
                const role = tokenResult.claims.role;

                setUserRole(role);

                if (role !== "broker" && role !== "underwriter") {
                    setErrorMessage("You do not have permission to access messages.");
                    setLoading(false);
                    return;
                }

                let applicationsQuery;

                if (role === "underwriter") {
                    applicationsQuery = collection(db, "applications");
                } else {
                    applicationsQuery = query(
                        collection(db, "applications"),
                        where("assignedBrokerId", "==", currentUser.uid)
                    );
                }

                const applicationsSnapshot = await getDocs(applicationsQuery);

                const applicantList = await Promise.all(
                    applicationsSnapshot.docs.map(async (applicationDocument) => {
                        const applicationData = applicationDocument.data();

                        let applicantName = "Unknown Applicant";

                        if (applicationData.borrowerId) {
                            try {
                                const borrowerDocument = await getDoc(
                                    doc(db, "users", applicationData.borrowerId)
                                );

                                if (borrowerDocument.exists()) {
                                    applicantName =
                                        borrowerDocument.data().name || "Unknown Applicant";
                                }
                            } catch (error) {
                                console.error("Applicant name error:", error);
                            }
                        }

                        return {
                            applicationID: applicationDocument.id,
                            borrowerId: applicationData.borrowerId,
                            applicantName: applicantName
                        };
                    })
                );

                setApplicants(applicantList);

                // Only load conversations involving the signed-in staff member.
                const conversationsQuery = query(
                    collection(db, "conversations"),
                    where("participants", "array-contains", currentUser.uid)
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

                        setConversations(conversationList);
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
                setErrorMessage("Unable to load applicants or conversations.");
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

    // Match each application with this staff member's conversation.
    const applicantList = applicants.map((applicant) => {
        const existingConversation = conversations.find((conversation) => {
            return conversation.applicationID === applicant.applicationID;
        });

        return {
            ...applicant,
            conversation: existingConversation || null
        };
    });

    // Put the most recently active conversations first.
    applicantList.sort((a, b) => {
        const dateA = a.conversation && a.conversation.lastMessageAt
            ? a.conversation.lastMessageAt.toMillis()
            : 0;

        const dateB = b.conversation && b.conversation.lastMessageAt
            ? b.conversation.lastMessageAt.toMillis()
            : 0;

        return dateB - dateA;
    });

    const filteredApplicants = applicantList.filter((applicant) => {
        return applicant.applicantName.toLowerCase().includes(searchTerm.toLowerCase())
            || applicant.applicationID.toLowerCase().includes(searchTerm.toLowerCase());
    });

    // Load messages when a conversation is selected.
    useEffect(() => {
        if (!selectedConversation || !selectedConversation.id) {
            setMessages([]);
            return;
        }

        const messagesQuery = query(
            collection(
                db,
                "conversations",
                selectedConversation.id,
                "messages"
            ),
            orderBy("sentAt", "asc")
        );

        const unsubscribeMessages = onSnapshot(
            messagesQuery,
            (snapshot) => {
                const messageList = snapshot.docs.map((document) => {
                    return {
                        id: document.id,
                        ...document.data()
                    };
                });

                setMessages(messageList);
            },
            (error) => {
                console.error("Message loading error:", error);
                setErrorMessage("Unable to load this conversation's messages.");
            }
        );

        return () => unsubscribeMessages();
    }, [selectedConversation]);

    // Select an applicant, whether or not a conversation exists.
    function openApplicant(applicant) {
        setErrorMessage("");
        setNewMessage("");

        if (applicant.conversation) {
            setSelectedConversation(applicant.conversation);
        } else {
            setSelectedConversation({
                id: null,
                applicationID: applicant.applicationID,
                borrowerId: applicant.borrowerId,
                applicantName: applicant.applicantName
            });
        }
    }

    // Send a message or create a new conversation first.
    async function sendMessage() {
        if (!newMessage.trim() || !selectedConversation || !user) {
            return;
        }

        if (!selectedConversation.borrowerId) {
            setErrorMessage("This application does not have an applicant linked to it.");
            return;
        }

        const messageText = newMessage.trim();

        setMessageLoading(true);
        setErrorMessage("");

        try {
            let conversationId = selectedConversation.id;

            // Create a separate conversation for this staff member.
            if (!conversationId) {
                const newConversationRef = doc(collection(db, "conversations"));

                await setDoc(newConversationRef, {
                    applicationID: selectedConversation.applicationID,
                    conversationID: newConversationRef.id,
                    createdAt: serverTimestamp(),
                    lastMessage: messageText,
                    lastMessageAt: serverTimestamp(),
                    participants: [
                        user.uid,
                        selectedConversation.borrowerId
                    ]
                });

                conversationId = newConversationRef.id;

                setSelectedConversation({
                    ...selectedConversation,
                    id: conversationId
                });
            }

            const messagesCollection = collection(
                db,
                "conversations",
                conversationId,
                "messages"
            );

            await addDoc(messagesCollection, {
                senderID: user.uid,
                text: messageText,
                sentAt: serverTimestamp(),
                read: false
            });

            // Update the conversation preview and timestamp.
            await updateDoc(
                doc(db, "conversations", conversationId),
                {
                    lastMessage: messageText,
                    lastMessageAt: serverTimestamp()
                }
            );

            setNewMessage("");

        } catch (error) {
            console.error("Send message error:", error);
            setErrorMessage("Your message could not be sent. Please try again.");
        }

        setMessageLoading(false);
    }

    return (
        <main className="applications-page">
            <header className="page-header">
                <h2>Messages</h2>
                <p>
                    Communicate directly with applicants about their mortgage applications.
                </p>
            </header>

            {errorMessage && (
                <p className="error-message">{errorMessage}</p>
            )}

            {loading ? (
                <p>Loading applicants...</p>
            ) : (
                <div className="messages-layout">

                    <section className="conversation-list">
                        <h3>
                            {userRole === "underwriter"
                                ? "All Applicants"
                                : "My Applicants"}
                        </h3>

                        <input
                            type="text"
                            className="applicant-search"
                            placeholder="Search applicants..."
                            value={searchTerm}
                            onChange={(event) => setSearchTerm(event.target.value)}
                        />

                        {filteredApplicants.length === 0 && (
                            <p>No applicants found.</p>
                        )}

                        {filteredApplicants.map((applicant) => (
                            <button
                                key={applicant.applicationID}
                                type="button"
                                className={
                                    selectedConversation &&
                                    selectedConversation.applicationID === applicant.applicationID
                                        ? "conversation-item selected"
                                        : "conversation-item"
                                }
                                onClick={() => openApplicant(applicant)}
                            >
                                <strong>{applicant.applicantName}</strong>

                                <small>
                                    Application: {applicant.applicationID}
                                </small>

                                <span>
                                    {applicant.conversation
                                        ? applicant.conversation.lastMessage || "Conversation started"
                                        : "Start a conversation"}
                                </span>

                                <small>
                                    {applicant.conversation &&
                                    applicant.conversation.lastMessageAt
                                        ? applicant.conversation.lastMessageAt.toDate().toLocaleString()
                                        : "No messages yet"}
                                </small>
                            </button>
                        ))}
                    </section>

                    <section className="chat-window">
                        {!selectedConversation ? (
                            <p>Select an applicant to view or start a conversation.</p>
                        ) : (
                            <>
                                <h3>{selectedConversation.applicantName}</h3>

                                <small>
                                    Application: {selectedConversation.applicationID}
                                </small>

                                <div className="message-history">
                                    {messages.length === 0 && (
                                        <p>
                                            No messages yet. Send the first message to start this conversation.
                                        </p>
                                    )}

                                    {messages.map((message) => (
                                        <div
                                            key={message.id}
                                            className={
                                                message.senderID === user.uid
                                                    ? "message-bubble sent"
                                                    : "message-bubble received"
                                            }
                                        >
                                            <p>{message.text}</p>

                                            <small>
                                                {message.sentAt
                                                    ? message.sentAt.toDate().toLocaleString()
                                                    : "Sending..."}
                                            </small>
                                        </div>
                                    ))}
                                </div>

                                <div className="message-input-area">
                                    <input
                                        type="text"
                                        value={newMessage}
                                        onChange={(event) => setNewMessage(event.target.value)}
                                        onKeyDown={(event) => {
                                            if (event.key === "Enter") {
                                                sendMessage();
                                            }
                                        }}
                                        placeholder="Type your message..."
                                    />

                                    <button
                                        type="button"
                                        onClick={sendMessage}
                                        disabled={messageLoading || !newMessage.trim()}
                                    >
                                        {messageLoading ? "Sending..." : "Send"}
                                    </button>
                                </div>
                            </>
                        )}
                    </section>

                </div>
            )}
        </main>
    );
}

export default Messages;