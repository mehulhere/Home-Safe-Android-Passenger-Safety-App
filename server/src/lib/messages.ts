export type AlertMessageInput = {
  passengerName: string;
  mapLink: string;
  destination: string;
  localTime: string;
  trackingLink?: string;
};

export function earlyWarningMessage(input: AlertMessageInput) {
  return `ROUTEGUARD WARNING: ${input.passengerName}'s vehicle has remained off the selected route and is still moving. Current location: ${input.mapLink}. Trip destination: ${input.destination}. Time: ${input.localTime}.`;
}

export function emergencyMessage(input: AlertMessageInput) {
  const tracking = input.trackingLink ? ` Live trip and evidence: ${input.trackingLink}.` : "";
  return `ROUTEGUARD EMERGENCY: ${input.passengerName}'s vehicle did not stop after an off-route safety alarm. Emergency calling has been opened on their phone. Current location: ${input.mapLink}. Trip destination: ${input.destination}.${tracking} Time: ${input.localTime}.`;
}
