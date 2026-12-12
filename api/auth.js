// Accept either the Supabase project root URL or the REST URL copied from
// the dashboard (which may end in /rest/v1). Auth endpoints live at /auth/v1.
const RAW_SUPABASE_URL = (process.env.SUPABASE_URL || "").trim().replace(/\\/+$/, "");
const SUPABASE_URL = RAW_SUPABASE_URL.replace(/\\/rest\\/v1$/i, "");
const SUPABASE_KEY = process.env.SUPABASE_PUBLISHABLE_KEY;

export default async function handler(req, res) {
  if (req.method !== "POST") {
    return res.status(405).json({ error: "Method not allowed." });
  }

  if (!SUPABASE_URL || !SUPABASE_KEY) {
    console.error("Supabase environment variables are missing.");
    return res.status(500).json({ error: "Account service is not configured yet." });
  }

  const body = req.body || {};
  const action = typeof body.action === "string" ? body.action : "";
  const email = typeof body.email === "string" ? body.email.trim() : "";
  const password = typeof body.password === "string" ? body.password : "";
  const refreshToken = typeof body.refreshToken === "string" ? body.refreshToken : "";
  const accessToken = typeof body.accessToken === "string" ? body.accessToken : "";

  const routes = {
    signup: "/auth/v1/signup",
    signin: "/auth/v1/token?grant_type=password",
    refresh: "/auth/v1/token?grant_type=refresh_token",
    signout: "/auth/v1/logout?scope=local",
  };

  if (!routes[action]) {
    return res.status(400).json({ error: "Unsupported account action." });
  }

  if (action === "signup" || action === "signin") {
    if (!email || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      return res.status(400).json({ error: "Enter a valid email address." });
    }
    if (password.length < 8 || password.length > 128) {
      return res.status(400).json({ error: "Password must be between 8 and 128 characters." });
    }
  }

  if (action === "refresh" && !refreshToken) {
    return res.status(400).json({ error: "A refresh token is required." });
  }
  if (action === "signout" && !accessToken) {
    return res.status(400).json({ error: "You are already signed out." });
  }

  const payload = action === "signup" || action === "signin"
    ? { email, password }
    : action === "refresh"
      ? { refresh_token: refreshToken }
      : null;

  try {
    const response = await fetch(`${SUPABASE_URL}${routes[action]}`, {
      method: action === "signout" ? "POST" : "POST",
      headers: {
        apikey: SUPABASE_KEY,
        Authorization: `Bearer ${action === "signout" ? accessToken : SUPABASE_KEY}`,
        "Content-Type": "application/json",
      },
      ...(payload ? { body: JSON.stringify(payload) } : {}),
    });

    const raw = await response.text();
    let data = {};
    try { data = raw ? JSON.parse(raw) : {}; } catch (_error) {
      data = { error: "The account service returned an unreadable response." };
    }

    if (!response.ok) {
      const message = data.msg || data.message || data.error_description || data.error || "Account request failed.";
      return res.status(response.status).json({ error: String(message).slice(0, 240) });
    }

    return res.status(200).json(data);
  } catch (error) {
    console.error("Supabase account request failed:", error.message);
    return res.status(502).json({ error: "Could not reach the account service. Check your internet connection." });
  }
}
