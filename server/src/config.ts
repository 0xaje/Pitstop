/** Configuration from the environment (.env at the repo root, never committed). */
function num(name: string, fallback: number): number {
  const v = Number(process.env[name]);
  return Number.isFinite(v) && v > 0 ? v : fallback;
}

export const config = {
  port: num("PORT", 8797),
  nebius: {
    apiKey: process.env.NEBIUS_API_KEY?.trim() || null,
    baseURL: process.env.NEBIUS_BASE_URL?.trim() || "https://api.tokenfactory.nebius.com/v1/",
    model: process.env.NEBIUS_MODEL?.trim() || "deepseek-ai/DeepSeek-V4.1-Flash-1017",
  },
  monid: {
    apiKey: process.env.MONID_API_KEY?.trim() || null,
    baseURL: process.env.MONID_BASE_URL?.trim() || "https://api.monid.ai",
    maxCostPerCall: num("MONID_MAX_COST_PER_CALL", 0.02),
    budgetPerQuestion: num("MONID_BUDGET_PER_QUESTION", 0.05),
    /** How long to wait for an async (202) run before giving up. */
    runTimeoutMs: num("MONID_RUN_TIMEOUT_MS", 30_000), // a driver shouldn't wait longer; the app gives up at 90 s
    cacheTtlMs: 60 * 60 * 1000,
  },
};

/** Sample mode: a missing key switches that half of the pipeline to labelled offline sample data. */
export const sampleMode = {
  places: !config.monid.apiKey,
  model: !config.nebius.apiKey,
};
