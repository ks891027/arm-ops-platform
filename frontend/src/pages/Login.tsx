import { useState, type FormEvent } from "react";
import { api } from "../api";

export default function Login({ onLogin }: { onLogin: (token: string) => void }) {
  const [email, setEmail] = useState("admin@armops.local");
  const [password, setPassword] = useState("");
  const [error, setError] = useState("");

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      const { token } = await api<{ token: string }>("/api/auth/login", { method: "POST", json: { email, password } });
      onLogin(token);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card login" onSubmit={submit}>
      <h1>Arm Ops 登入</h1>
      <label>Email<input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required /></label>
      <label>密碼<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required /></label>
      {error && <p className="error">{error}</p>}
      <button type="submit" className="primary">登入</button>
    </form>
  );
}
