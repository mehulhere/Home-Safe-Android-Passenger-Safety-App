import { describe, expect, it } from "vitest";
import { earlyWarningMessage, emergencyMessage } from "./messages";

const input = {
  passengerName: "Asha",
  mapLink: "https://maps.google.com/?q=28.1,77.2",
  destination: "North Station",
  localTime: "10:15 PM",
  trackingLink: "https://example.test/e/share",
};

describe("alert messages", () => {
  it("describes an early warning without claiming police were called", () => {
    const message = earlyWarningMessage(input);
    expect(message).toContain("remained off the selected route");
    expect(message).not.toContain("still moving");
    expect(message).toContain(`Latest known location: ${input.mapLink}`);
    expect(message.toLowerCase()).not.toContain("police called");
  });

  it("asks recipients to act without claiming that the dialer opened", () => {
    const message = emergencyMessage(input);
    expect(message).toContain("could not confirm a stop");
    expect(message).toContain("call emergency services if needed");
    expect(message).not.toContain("Emergency calling has been opened");
    expect(message).toContain(input.trackingLink);
    expect(message).not.toContain("Police have been called");
  });

  it("omits the optional evidence link when none is available", () => {
    const message = emergencyMessage({ ...input, trackingLink: undefined });
    expect(message).not.toContain("Live trip and evidence");
    expect(message).toContain(input.mapLink);
  });

  it("includes passenger, destination, time, and location in both stages", () => {
    for (const message of [earlyWarningMessage(input), emergencyMessage(input)]) {
      expect(message).toContain(input.passengerName);
      expect(message).toContain(`Trip destination: ${input.destination}.`);
      expect(message).toContain(input.localTime);
      expect(message).toContain(input.mapLink);
    }
  });
});
