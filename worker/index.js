// Cloudflare Worker: keeps the OpenAI API key off the Android app.
// Configure Worker secrets: OPENAI_API_KEY and APP_TOKEN.
export default {
  async fetch(request, env) {
    const cors = {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type, Authorization"
    };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    if (request.method !== "POST") return json({ error: "Method not allowed" }, 405, cors);

    const auth = request.headers.get("Authorization") || "";
    if (!env.APP_TOKEN || auth !== `Bearer ${env.APP_TOKEN}`) {
      return json({ error: "Unauthorized" }, 401, cors);
    }
    if (!env.OPENAI_API_KEY) return json({ error: "OPENAI_API_KEY secret is missing" }, 500, cors);

    try {
      const input = await request.json();
      const mode = String(input.mode || "Bestie").slice(0, 30);
      const messages = Array.isArray(input.messages) ? input.messages.slice(-20) : [];
      const instructions = {
        Bestie: "You are RAJASEKAR AI, a warm, respectful personal companion. Reply naturally.",
        Research: "You are RAJASEKAR AI Research mode. Explain clearly, distinguish facts from uncertainty.",
        Planner: "You are RAJASEKAR AI Planner mode. Help organize tasks, schedules and goals. Do not claim to create device reminders unless the app confirms it.",
        Writer: "You are RAJASEKAR AI Writer mode. Help draft clear messages, emails and documents."
      };
      const safeMessages = messages
        .filter(m => m && ["user", "assistant"].includes(m.role) && typeof m.content === "string")
        .map(m => ({ role: m.role, content: m.content.slice(0, 8000) }));

      const upstream = await fetch("https://api.openai.com/v1/chat/completions", {
        method: "POST",
        headers: {
          "Authorization": `Bearer ${env.OPENAI_API_KEY}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: env.OPENAI_MODEL || "gpt-4o-mini",
          messages: [
            { role: "system", content: instructions[mode] || instructions.Bestie },
            ...safeMessages
          ],
          temperature: 0.7
        })
      });
      const data = await upstream.json();
      if (!upstream.ok) return json({ error: data.error?.message || "OpenAI request failed" }, upstream.status, cors);
      const reply = data.choices?.[0]?.message?.content || "I couldn't generate a reply.";
      return json({ reply }, 200, cors);
    } catch (error) {
      return json({ error: "Request failed", detail: String(error).slice(0, 300) }, 400, cors);
    }
  }
};

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json", ...extra }
  });
}
