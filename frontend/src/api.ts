import { ElMessage } from "element-plus";
export type Row = Record<string, any>;
export async function api(path: string, options: RequestInit = {}) {
  const headers = new Headers(options.headers);
  const token = localStorage.getItem("marine-token");
  if (token) headers.set("Authorization", `Bearer ${token}`);
  if (options.body && !(options.body instanceof FormData))
    headers.set("Content-Type", "application/json");
  const res = await fetch("/api" + path, { ...options, headers });
  if (!res.ok) {
    const body = await res
      .json()
      .catch(() => ({ error: `请求失败 (${res.status})` }));
    if (res.status === 401)
      window.dispatchEvent(new Event("marine-unauthorized"));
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
export function notify(error: unknown) {
  ElMessage.error(error instanceof Error ? error.message : "操作失败");
}
export async function imageURL(id: string) {
  const res = await fetch(`/api/images/${id}/content`, {
    headers: {
      Authorization: `Bearer ${localStorage.getItem("marine-token")}`,
    },
  });
  if (!res.ok) throw new Error("图片加载失败");
  return URL.createObjectURL(await res.blob());
}
