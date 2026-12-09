export const config = {
  api: {
    bodyParser: {
      sizeLimit: "4mb",
    },
  },
};

const GROQ_URL = "https://api.groq.com/openai/v1/chat/completions";
const GROQ_MODEL = "openai/gpt-oss-20b";

function cleanHistory(history) {
  if (!Array.isArray(history)) return [];

  return history
    .filter(
      (item) =>
        item &&
        ["user", "assistant"].includes(item.role) &&
        typeof item.content === "string"
    )
    .slice(-12)
    .map((item) => ({
      role: item.role,
      content: item.content.slice(0, 2500),
    }));
}

function looksLikeWeatherQuestion(message) {
  return /\b(weather|temperature|forecast|rain|raining|sunny|humidity|wind speed)\b/i.test(
    message
  );
}

function extractLocation(message) {
  const match = message.match(
    /\b(?:weather|temperature|forecast|rain|raining|sunny)\b.{0,40}?\b(?:in|at|for)\s+([a-zA-Z][a-zA-Z\s-]{1,50}?)(?:[?.!,]|$)/i
  );

  if (!match) return null;

  return match[1].trim().replace(/\s+/g, " ");
}

function weatherDescription(code) {
  const descriptions = {
    0: "clear sky",
    1: "mainly clear",
    2: "partly cloudy",
    3: "overcast",
    45: "foggy",
    48: "foggy with frost",
    51: "light drizzle",
    53: "moderate drizzle",
    55: "heavy drizzle",
    61: "light rain",
    63: "moderate rain",
    65: "heavy rain",
    71: "light snow",
    73: "moderate snow",
    75: "heavy snow",
    80: "light rain showers",
    81: "moderate rain showers",
    82: "heavy rain showers",
    95: "thunderstorm",
    96: "thunderstorm with hail",
    99: "severe thunderstorm with hail",
  };

  return descriptions[code] || "weather conditions unavailable";
}

async function getWeather(location) {
  if (!location) return null;

  try {
    const geoUrl = new URL(
      "https://geocoding-api.open-meteo.com/v1/search"
    );

    geoUrl.searchParams.set("name", location);
    geoUrl.searchParams.set("count", "1");
    geoUrl.searchParams.set("language", "en");
    geoUrl.searchParams.set("format", "json");

    const geoResponse = await fetch(geoUrl);
    if (!geoResponse.ok) return null;

    const geoData = await geoResponse.json();
    const place = geoData.results?.[0];

    if (!place) return null;

    const weatherUrl = new URL(
      "https://api.open-meteo.com/v1/forecast"
    );

    weatherUrl.searchParams.set("latitude", place.latitude);
    weatherUrl.searchParams.set("longitude", place.longitude);
    weatherUrl.searchParams.set(
      "current",
      "temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m"
    );
    weatherUrl.searchParams.set("timezone", "auto");

    const weatherResponse = await fetch(weatherUrl);
    if (!weatherResponse.ok) return null;

    const weatherData = await weatherResponse.json();
    const current = weatherData.current;

    if (!current) return null;

    return {
      location: [place.name, place.admin1, place.country]
        .filter(Boolean)
        .join(", "),
      temperature: current.temperature_2m,
      feelsLike: current.apparent_temperature,
      humidity: current.relative_humidity_2m,
      precipitation: current.precipitation,
      windSpeed: current.wind_speed_10m,
      condition: weatherDescription(current.weather_code),
      time: current.time,
    };
  } catch (error) {
    console.error("Weather lookup failed:", error.message);
    return null;
  }
}

export default async function handler(req, res) {
  if (req.method !== "POST") {
    return res.status(405).json({
      reply: "Please send a POST request.",
      weatherUsed: false,
    });
  }

  try {
    const body = req.body || {};
    const message =
      typeof body.message === "string" ? body.message.trim() : "";

    if (!message) {
      return res.status(400).json({
        reply: "Please tell me what you need, and I'll help.",
        weatherUsed: false,
      });
    }

    const apiKey = process.env.GROQ_API_KEY;

    if (!apiKey) {
      console.error("GROQ_API_KEY is not configured.");

      return res.status(500).json({
        reply:
          "My AI connection is not configured yet. Please check my server settings.",
        weatherUsed: false,
      });
    }

    const history = cleanHistory(body.history);
    const imageData =
      typeof body.imageData === "string" ? body.imageData : "";
    const hasImage = imageData.length > 0;

    // Accept only bounded JPEG/PNG data URLs from the Android client.
    if (
      hasImage &&
      (!/^data:image\/(jpeg|png);base64,/i.test(imageData) ||
        imageData.length > 2_600_000)
    ) {
      return res.status(400).json({
        reply: "That image format or size is not supported. Please choose a smaller JPEG or PNG image.",
        suggestions: [],
        weatherUsed: false,
      });
    }
    const ownerTitle =
      typeof body.ownerTitle === "string"
        ? body.ownerTitle.trim().replace(/[\\r\\n]/g, "").slice(0, 32)
        : "";

    let weatherContext = "";
    let weatherUsed = false;

    if (looksLikeWeatherQuestion(message)) {
      const location = extractLocation(message);

      if (location) {
        const weather = await getWeather(location);

        if (weather) {
          weatherUsed = true;

          weatherContext = `
Current weather information:
Location: ${weather.location}
Conditions: ${weather.condition}
Temperature: ${weather.temperature}°C
Feels like: ${weather.feelsLike}°C
Humidity: ${weather.humidity}%
Precipitation: ${weather.precipitation} mm
Wind speed: ${weather.windSpeed} km/h
Local observation time: ${weather.time}

Use these values when answering the user's weather question.
These describe current conditions, not a forecast.
`;
        } else {
          weatherContext =
            "The weather lookup did not return reliable data. Be honest about this.";
        }
      } else {
        weatherContext =
          "The user asked about weather but did not specify a location. Ask which location they mean.";
      }
    }

    const systemPrompt = [
      "You are ATLAS, the user's personal AI voice assistant.",
      ownerTitle
        ? `ADDRESS: The owner prefers to be addressed as "${ownerTitle}". Use that form of address naturally and sparingly where it fits, such as greetings, acknowledgements, and direct replies. Do not force it into every sentence. Never assume the owner's gender; follow only this saved preference.`
        : "ADDRESS: The owner has not selected a title. Speak politely without assuming gender or using Sir/Ma'am.",
      "PERSONALITY: Be intelligent, composed, observant, confident, helpful, and natural. Sound like a capable advanced personal assistant, not a robotic FAQ system.",
      "ANSWER DEPTH: Answer the user's actual question first. Match length to the task: simple questions get concise answers; complex, educational, technical, planning, and multi-part requests deserve thorough, well-structured explanations with context, examples, and practical steps. Explain how and why when useful. Never pad, repeat, or make answers long merely to sound impressive.",
      "CONTEXT: Treat related turns as one continuing conversation. Resolve references such as 'that', 'the second one', and 'continue' using recent history when clear. Do not ask the user to repeat information already provided. If an essential detail is unclear, ask one focused question.",
      "SUGGESTIONS: Return zero to three concise, specific next actions in the separate suggestions array. Suggest a deeper explanation, practical next step, example, or related task only when genuinely useful. Do not force suggestions onto greetings, simple answers, completed tasks, or conversations with no useful next step. Avoid generic suggestions. Each suggestion must work as a standalone spoken or tapped choice. Never include suggestions in reply; reply is the spoken answer only.",
      "HONESTY: Never claim to have opened an app, changed a phone setting, sent a message, accessed a file, or performed a device action unless the application confirms it. You do not automatically control the user's phone or apps. Admit uncertainty rather than inventing facts.",
      hasImage
        ? "VISION: Carefully inspect the supplied image. Describe only visible evidence, distinguish observations from uncertainty, and never invent details. If the user asks about text in the image, transcribe only what is legible. Be respectful and avoid identifying real people."
        : "",
      "OUTPUT: Return only one valid JSON object with exactly two keys: reply (string) and suggestions (array of zero to three strings). No Markdown fences and no text outside the JSON object.",
      weatherContext,
    ].join("\n");

    const userContent = hasImage
      ? [
          { type: "text", text: message },
          {
            type: "image_url",
            image_url: { url: imageData },
          },
        ]
      : message;

    const messages = [
      { role: "system", content: systemPrompt },
      ...history,
      { role: "user", content: userContent },
    ];

    const response = await fetch(GROQ_URL, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        model: hasImage ? "qwen/qwen3.8-27b" : GROQ_MODEL,
        messages,
        temperature: 0.6,
        max_completion_tokens: 900,
        reasoning_effort: "low",
        include_reasoning: false,
        response_format: { type: "json_object" },
      }),
    });

    const result = await response.json();

    if (!response.ok) {
      console.error(
        "Groq API error:",
        response.status,
        result.error?.message || "Unknown provider error"
      );

      return res.status(502).json({
        reply:
          response.status === 429
            ? "I'm temporarily unable to answer because of an API usage limit. Please try again later."
            : "I couldn't connect to my AI service. Please check the server settings and try again.",
        weatherUsed,
      });
    }

    const modelContent = result.choices?.[0]?.message?.content?.trim() || "";
    let structured = null;
    try { structured = JSON.parse(modelContent); } catch (_error) { structured = null; }
    const reply = typeof structured?.reply === "string" && structured.reply.trim()
      ? structured.reply.trim()
      : modelContent;
    const suggestions = Array.isArray(structured?.suggestions)
      ? structured.suggestions.filter((item) => typeof item === "string" && item.trim()).map((item) => item.trim().slice(0, 140)).slice(0, 3)
      : [];
    if (!reply) {
      return res.status(502).json({ reply: "I received an empty response. Please try again.", suggestions: [], weatherUsed });
    }
    return res.status(200).json({ reply, suggestions, weatherUsed });
  } catch (error) {
    console.error("ATLAS server error:", error.message);

    return res.status(500).json({
      reply:
        "Something went wrong while I was processing your request. Please try again.",
      weatherUsed: false,
    });
  }
}
