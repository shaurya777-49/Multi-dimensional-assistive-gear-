export class AssistiveHazardApp {
  constructor({
    gpsCooldownMs = 4000,
    ttsCooldownMs = 2500,
    gpsSender = async (payload) => console.log("[GPS SENT]", payload),
    ttsSpeaker = (text) => {
      if (typeof window !== "undefined" && "speechSynthesis" in window) {
        const utter = new SpeechSynthesisUtterance(text);
        window.speechSynthesis.cancel();
        window.speechSynthesis.speak(utter);
      } else {
        console.log("[TTS ALERT]", text);
      }
    },
    gpsProvider = () => ({
      lat: 26.5841,
      lng: 84.9107,
      accuracyM: 12,
      source: "simulated-gps",
    }),
  } = {}) {
    this.gpsCooldownMs = gpsCooldownMs;
    this.ttsCooldownMs = ttsCooldownMs;
    this.gpsSender = gpsSender;
    this.ttsSpeaker = ttsSpeaker;
    this.gpsProvider = gpsProvider;

    this.lastGpsSentAt = 0;
    this.lastTtsAt = 0;
    this.timerId = null;
    this.logs = [];
  }

  async processFrame({ detectedType, label = "object", distanceCm = null }, now = Date.now()) {
    const isVehicle = detectedType === "vehicle";

    if (isVehicle) {
      if (now - this.lastGpsSentAt >= this.gpsCooldownMs) {
        this.lastGpsSentAt = now;
        const coords = this.gpsProvider();
        const payload = {
          event: "VEHICLE_DETECTED",
          label,
          distanceCm,
          gps: coords,
          timestamp: new Date(now).toISOString(),
        };
        await this.gpsSender(payload);
        const entry = { mode: "GPS", payload };
        this.logs.push(entry);
        return entry;
      }
      return { mode: "GPS_COOLDOWN", skipped: true };
    }

    if (now - this.lastTtsAt >= this.ttsCooldownMs) {
      this.lastTtsAt = now;
      const message =
        distanceCm !== null
          ? `Alert: ${label} at ${distanceCm} centimeters`
          : `Alert: ${label} ahead`;
      this.ttsSpeaker(message);
      const entry = { mode: "TTS", message, timestamp: new Date(now).toISOString() };
      this.logs.push(entry);
      return entry;
    }

    return { mode: "TTS_COOLDOWN", skipped: true };
  }

  startLoop(getFrame, intervalMs = 1200) {
    if (this.timerId) return;
    this.timerId = setInterval(async () => {
      const frame = await getFrame();
      await this.processFrame(frame, Date.now());
    }, intervalMs);
  }

  stopLoop() {
    if (!this.timerId) return;
    clearInterval(this.timerId);
    this.timerId = null;
  }
}

