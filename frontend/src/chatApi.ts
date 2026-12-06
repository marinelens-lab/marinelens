import { api, post, type ContactDetails } from "./api";

export type ChatMode = "chat" | "support";
export type ContactKind = "ADMIN" | "AI" | "FRIEND" | "SUPPORT";

export type ChatContact = {
  id: string;
  kind: ContactKind;
  name: string;
  username: string | null;
  userId: string | null;
  hasAvatar: boolean;
  fixed: boolean;
  lastMessage: string | null;
  lastMessageId: number | null;
  lastMessageAt: string | null;
  unreadCount: number;
};

export type FriendRequest = {
  id: number;
  userId: string;
  name: string;
  username: string;
  hasAvatar: boolean;
  createdAt: string;
};

export type ChatUser = Pick<
  FriendRequest,
  "userId" | "name" | "username" | "hasAvatar"
> & {
  relationship: "NONE" | "FRIEND" | "INCOMING" | "OUTGOING" | "FIXED";
};

export type ChatOverview = {
  contacts: ChatContact[];
  incomingRequests: FriendRequest[];
  outgoingRequests: FriendRequest[];
  aiConfigured: boolean;
};

export type ChatMessage = {
  id: number;
  text: string;
  mine: boolean;
  createdAt: string;
};

type MessagePage = { messages: ChatMessage[]; hasMore: boolean };
type SendResult = { messages: ChatMessage[]; replyError: string | null };
export type PublicAdminContact = ContactDetails & { id: string; name: string };

function contactPath(id: string) {
  return `/chat/contacts/${encodeURIComponent(id)}`;
}

export const chatApi = {
  overview(mode: ChatMode = "chat"): Promise<ChatOverview> {
    return api(
      mode === "support" ? "/chat/overview?mode=support" : "/chat/overview",
    );
  },
  users(query: string): Promise<ChatUser[]> {
    return api(`/chat/users?${new URLSearchParams({ q: query })}`);
  },
  requestFriend(userId: string) {
    return post("/chat/friend-requests", { userId });
  },
  decideRequest(id: number, decision: "accept" | "reject") {
    return post(`/chat/friend-requests/${id}/${decision}`, {});
  },
  removeFriend(userId: string) {
    return api(`/chat/friends/${encodeURIComponent(userId)}`, {
      method: "DELETE",
    });
  },
  messages(id: string, before?: number): Promise<MessagePage> {
    const query = before === undefined ? "" : `?before=${before}`;
    return api(`${contactPath(id)}/messages${query}`);
  },
  send(id: string, text: string, page?: string): Promise<SendResult> {
    return post(
      `${contactPath(id)}/messages`,
      id === "ai" && page ? { text, page } : { text },
    );
  },
  read(id: string, throughId: number) {
    return post(`${contactPath(id)}/read`, { throughId });
  },
  adminContacts(): Promise<PublicAdminContact[]> {
    return api("/contact/admins");
  },
};

export function unreadCount(overview: ChatOverview) {
  return overview.contacts.reduce(
    (total, contact) => total + contact.unreadCount,
    overview.incomingRequests.length,
  );
}
