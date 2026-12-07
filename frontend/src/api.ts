import { ElMessage } from "element-plus";
export type Row = Record<string, any>;
export type ProfileGender = "" | "male" | "female" | "other";
export type ProfileDetails = {
  display_name: string;
  signature: string;
  bio: string;
  gender: ProfileGender;
  region: string;
  phone: string;
  wechat: string;
  qq: string;
};
export type Profile = ProfileDetails & { username: string; email: string; has_avatar: boolean };
export type PublicProfile = Pick<Profile, "username" | "display_name" | "signature" | "bio" | "gender" | "region" | "has_avatar">;
export type ContactDetails = { phone: string; wechat: string; qq: string; note: string };
let sessionToken = localStorage.getItem("marine-token");

export function getSessionToken() {
  return sessionToken;
}

export function saveSession(token: string, username: string) {
  sessionToken = token;
  localStorage.setItem("marine-user", username);
  localStorage.setItem("marine-token", token);
}

export function forgetSession() {
  const token = sessionToken;
  sessionToken = null;
  if (token && token === localStorage.getItem("marine-token")) {
    localStorage.removeItem("marine-token");
    localStorage.removeItem("marine-user");
  }
}

export function expireSession(token: string | null) {
  if (token && token === sessionToken) window.dispatchEvent(new Event("marine-unauthorized"));
}

export async function api(path: string, options: RequestInit = {}) {
  const headers = new Headers(options.headers);
  const token = getSessionToken();
  if (token) headers.set("Authorization", `Bearer ${token}`);
  if (options.body && !(options.body instanceof FormData))
    headers.set("Content-Type", "application/json");
  const res = await fetch("/api" + path, { ...options, headers });
  if (!res.ok) {
    const body = await res
      .json()
      .catch(() => ({ error: `请求失败 (${res.status})` }));
    if (res.status === 401) expireSession(token);
    throw new Error(body.error || body.detail || `请求失败 (${res.status})`);
  }
  if (
    options.headers &&
    new Headers(options.headers).get("Accept") === "application/octet-stream"
  )
    return res.blob();
  return res.json();
}
export const post = (path: string, body: any) =>
  api(path, { method: "POST", body: JSON.stringify(body) });
export function setCommunityFollowing(
  userId: string,
  following: boolean,
  signal?: AbortSignal,
): Promise<{ following: boolean; followers: number }> {
  return api(`/community/follows/${encodeURIComponent(userId)}`, {
    method: following ? "PUT" : "DELETE",
    signal,
  });
}
export function notify(error: unknown) {
  ElMessage.error(error instanceof Error ? error.message : "操作失败");
}
export async function protectedImageURL(path: string) {
  const token = getSessionToken();
  const res = await fetch(`/api${path}`, {
    headers: token ? { Authorization: `Bearer ${token}` } : undefined,
  });
  if (res.status === 401) expireSession(token);
  if (!res.ok) throw new Error("图片加载失败");
  return URL.createObjectURL(await res.blob());
}
export function imageURL(id: string) {
  return protectedImageURL(`/images/${id}/content`);
}
