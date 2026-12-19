export type AlertMessageInput = {
  passengerName: string;
  mapLink?: string;
  destination: string;
  localTime: string;
  trackingLink?: string;
  manual?: boolean;
};

export function earlyWarningMessage(input: AlertMessageInput) {
  return `ROUTEGUARD WARNING: ${input.passengerName}'s vehicle has remained off the selected route and is still moving. Current location: ${input.mapLink}. Trip destination: ${input.destination}. Time: ${input.localTime}.`;
}

export function emergencyMessage(input: AlertMessageInput) {
  const tracking = input.trackingLink ? ` Live trip and evidence: ${input.trackingLink}.` : "";
  const reason = input.manual
    ? `${input.passengerName} requested help during a protected trip.`
    : `${input.passengerName}'s vehicle did not stop after an off-route safety alarm.`;
  return `ROUTEGUARD EMERGENCY: ${reason} Please check on them and call emergency services if needed. Latest known location: ${input.mapLink ?? "unavailable"}. Trip destination: ${input.destination}.${tracking} Time: ${input.localTime}.`;
}
