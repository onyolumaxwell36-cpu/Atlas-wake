const MESHY_BASE = "https://api.meshy.ai/openapi/v2";
const MAX_IMAGE_URL_LENGTH = 2048;

function send(res, status, payload) {
  return res.status(status).json(payload);
}

function isAllowedImageUrl(value) {
  if (typeof value !== "string" || value.length > MAX_IMAGE_URL_LENGTH) return false;
  try {
    const url = new URL(value);
    return url.protocol === "https:" &&
      !url.username && !url.password &&
      (url.hostname === "upload.wikimedia.org" ||
       url.hostname.endsWith(".wikimedia.org"));
  } catch {
    return false;
  }
}

async function verifySession(req) {
  const authorization = req.headers.authorization || "";
  if (!authorization.startsWith("Bearer ")) return false;
  const supabaseUrl = process.env.SUPABASE_URL;
  const publishableKey = process.env.SUPABASE_PUBLISHABLE_KEY;
  if (!supabaseUrl || !publishableKey) return false;

  const response = await fetch(`${supabaseUrl.replace(/\/$/, "")}/auth/v1/user`, {
    headers: {
      apikey: publishableKey,
      Authorization: authorization,
    },
  });
  return response.ok;
}

export default async function handler(req, res) {
  if (req.method !== "POST") {
    return send(res, 405, { error: "Use POST for 3D generation requests." });
  }

  try {
    if (!(await verifySession(req))) {
      return send(res, 401, { error: "Sign in to your ATLAS account before creating a 3D model." });
    }

    const apiKey = process.env.MESHY_API_KEY;
    if (!apiKey) {
      return send(res, 503, {
        error: "The 3D generation service is not connected yet. Add MESHY_API_KEY to the ATLAS Vercel project settings.",
        code: "MESHY_NOT_CONFIGURED",
      });
    }

    const body = req.body || {};
    const headers = {
      Authorization: `Bearer ${apiKey}`,
      "Content-Type": "application/json",
      Accept: "application/json",
    };

    if (body.action === "create") {
      if (!isAllowedImageUrl(body.imageUrl)) {
        return send(res, 400, {
          error: "ATLAS can currently convert images found in its Wikimedia reference gallery.",
        });
      }

      const response = await fetch(`${MESHY_BASE}/image-to-3d`, {
        method: "POST",
        headers,
        body: JSON.stringify({
          image_url: body.imageUrl,
          ai_model: "meshy-7.5",
          should_texture: true,
          texture_model: "meshy-n1",
          target_formats: ["glb"],
        }),
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        console.error("Meshy create error:", response.status, result);
        return send(res, response.status === 402 ? 402 : 502, {
          error: response.status === 402
            ? "The 3D service needs available generation credits. No model was created."
            : "The 3D service could not start this model. Please try another image.",
        });
      }

      const taskId = result.id || result.task_id || result.result;
      if (typeof taskId !== "string" || !taskId) {
        return send(res, 502, { error: "The 3D service returned an invalid task reference." });
      }
      return send(res, 202, { taskId, status: result.status || "PENDING" });
    }

    if (body.action === "status") {
      const taskId = typeof body.taskId === "string" ? body.taskId : "";
      if (!/^[A-Za-z0-9_-]{8,100}$/.test(taskId)) {
        return send(res, 400, { error: "Invalid 3D task reference." });
      }

      const response = await fetch(`${MESHY_BASE}/tasks/${encodeURIComponent(taskId)}`, {
        headers: { Authorization: `Bearer ${apiKey}`, Accept: "application/json" },
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        console.error("Meshy status error:", response.status, result);
        return send(res, 502, { error: "ATLAS could not check the 3D generation status." });
      }

      const status = String(result.status || "UNKNOWN").toUpperCase();
      const modelUrl = result.output?.model_urls?.glb || "";
      if (status === "SUCCEEDED" && typeof modelUrl === "string" &&
          modelUrl.startsWith("https://")) {
        return send(res, 200, {
          status,
          progress: 100,
          modelUrl,
          expiresAt: result.expires_at || null,
        });
      }
      if (["FAILED", "CANCELED"].includes(status)) {
        return send(res, 200, {
          status,
          error: "The 3D service could not generate a model from this image.",
        });
      }
      return send(res, 200, {
        status,
        progress: Number.isFinite(result.progress) ? result.progress : 0,
      });
    }

    return send(res, 400, { error: "Unknown 3D generation action." });
  } catch (error) {
    console.error("ATLAS 3D endpoint error:", error.message);
    return send(res, 500, { error: "ATLAS could not complete the 3D generation request." });
  }
}
