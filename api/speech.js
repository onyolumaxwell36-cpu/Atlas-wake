const GROQ_SPEECH_URL = "https://api.groq.com/openai/v1/audio/speech";
const MODEL = "canopylabs/orpheus-v1-english";
const VOICES = new Set(["austin", "daniel", "troy"]);

export default async function handler(req, res) {
  if (req.method !== "POST") {
    return res.status(405).json({ error: "Use POST." });
  }

  // Speech generation is deliberately opt-in so a deployment cannot incur
  // provider usage until the account owner enables it in server settings.
  if (process.env.ATLAS_TTS_ENABLED !== "true") {
    return res.status(503).json({ error: "Natural voice is not enabled." });
  }

  const apiKey = process.env.GROQ_API_KEY;
  if (!apiKey) {
    return res.status(503).json({ error: "Speech provider is not configured." });
  }

  const input = typeof req.body?.input === "string" ? req.body.input.trim() : "";
  if (!input || input.length > 200) {
    return res.status(400).json({ error: "Speech text must contain 1 to 200 characters." });
  }

  const requestedVoice = typeof req.body?.voice === "string" ? req.body.voice : "";
  const voice = VOICES.has(requestedVoice) ? requestedVoice : "troy";

  try {
    const response = await fetch(GROQ_SPEECH_URL, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        model: MODEL,
        input: `[professionally, confidently, naturally] ${input}`,
        voice,
        response_format: "wav",
      }),
    });

    if (!response.ok) {
      const detail = await response.text();
      console.error("ATLAS speech provider error:", response.status, detail.slice(0, 300));
      return res.status(502).json({ error: "Speech generation failed." });
    }

    const audio = Buffer.from(await response.arrayBuffer());
    res.setHeader("Content-Type", "audio/wav");
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("Content-Length", String(audio.length));
    return res.status(200).send(audio);
  } catch (error) {
    console.error("ATLAS speech request failed:", error.message);
    return res.status(502).json({ error: "Speech service unavailable." });
  }
}
