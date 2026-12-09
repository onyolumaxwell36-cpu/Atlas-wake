const SUPABASE_URL = process.env.SUPABASE_URL;
const SUPABASE_KEY = process.env.SUPABASE_PUBLISHABLE_KEY;

async function supabase(path, token, options = {}) {
  return fetch(`${SUPABASE_URL}${path}`, {
    ...options,
    headers: {
      apikey: SUPABASE_KEY,
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
      ...(options.headers || {}),
    },
  });
}

export default async function handler(req, res) {
  if (req.method !== "POST") return res.status(405).json({ error: "Method not allowed." });
  if (!SUPABASE_URL || !SUPABASE_KEY) {
    return res.status(500).json({ error: "Cloud sync is not configured." });
  }

  const token = req.headers.authorization?.replace(/^Bearer\s+/i, "");
  if (!token) return res.status(401).json({ error: "Sign in to sync your ATLAS data." });

  try {
    const identityResponse = await fetch(`${SUPABASE_URL}/auth/v1/user`, {
      headers: { apikey: SUPABASE_KEY, Authorization: `Bearer ${token}` },
    });
    if (!identityResponse.ok) return res.status(401).json({ error: "Your session has expired. Please sign in again." });
    const user = await identityResponse.json();
    if (!user?.id) return res.status(401).json({ error: "Could not verify your ATLAS account." });

    const body = req.body || {};
    if (body.action === "save_profile") {
      const ownerTitle = typeof body.ownerTitle === "string" ? body.ownerTitle.trim().slice(0, 32) : "";
      const response = await supabase("/rest/v1/profiles?on_conflict=id", token, {
        method: "POST",
        headers: { Prefer: "resolution=merge-duplicates,return=minimal" },
        body: JSON.stringify({ id: user.id, owner_title: ownerTitle }),
      });
      if (!response.ok) {
        const message = await response.text();
        console.error("Profile sync failed:", response.status, message.slice(0, 300));
        return res.status(502).json({ error: "Could not save your owner preferences to the cloud." });
      }
      return res.status(200).json({ ok: true });
    }

    if (body.action === "load_profile") {
      const response = await supabase(`/rest/v1/profiles?id=eq.${encodeURIComponent(user.id)}&select=owner_title&limit=1`, token);
      if (!response.ok) return res.status(502).json({ error: "Could not load your cloud profile." });
      const rows = await response.json();
      return res.status(200).json({ ownerTitle: rows?.[0]?.owner_title || "" });
    }

    if (body.action === "sync_conversation") {
      const response = await supabase(
        `/rest/v1/conversations?user_id=eq.${encodeURIComponent(user.id)}&title=eq.ATLAS%20Chat&select=id&limit=1`,
        token
      );
      if (!response.ok) return res.status(502).json({ error: "Could not open your cloud conversation." });
      let rows = await response.json();
      let conversationId = rows?.[0]?.id;

      if (!conversationId) {
        const created = await supabase("/rest/v1/conversations", token, {
          method: "POST",
          headers: { Prefer: "return=representation" },
          body: JSON.stringify({ user_id: user.id, title: "ATLAS Chat" }),
        });
        if (!created.ok) return res.status(502).json({ error: "Could not create your cloud conversation." });
        const createdRows = await created.json();
        conversationId = createdRows?.[0]?.id;
      }
      if (!conversationId) return res.status(502).json({ error: "Cloud conversation was not created." });

      const messageResponse = await supabase(
        `/rest/v1/messages?conversation_id=eq.${encodeURIComponent(conversationId)}&user_id=eq.${encodeURIComponent(user.id)}&select=role,content,created_at&order=created_at.desc&limit=20`,
        token
      );
      if (!messageResponse.ok) return res.status(502).json({ error: "Could not load your cloud messages." });
      const messages = await messageResponse.json();
      return res.status(200).json({ conversationId, messages: Array.isArray(messages) ? messages.reverse() : [] });
    }

    if (body.action === "append_message") {
      const conversationId = typeof body.conversationId === "string" ? body.conversationId : "";
      const role = body.role === "assistant" ? "assistant" : body.role === "user" ? "user" : "";
      const content = typeof body.content === "string" ? body.content.trim().slice(0, 5000) : "";
      if (!conversationId || !role || !content) return res.status(400).json({ error: "A conversation, role, and message are required." });

      const response = await supabase("/rest/v1/messages", token, {
        method: "POST",
        headers: { Prefer: "return=minimal" },
        body: JSON.stringify({ conversation_id: conversationId, user_id: user.id, role, content }),
      });
      if (!response.ok) {
        const message = await response.text();
        console.error("Message sync failed:", response.status, message.slice(0, 300));
        return res.status(502).json({ error: "Could not save this message to the cloud." });
      }
      return res.status(200).json({ ok: true });
    }

    return res.status(400).json({ error: "Unsupported cloud sync action." });
  } catch (error) {
    console.error("ATLAS cloud sync error:", error.message);
    return res.status(502).json({ error: "Cloud sync is temporarily unavailable." });
  }
}
