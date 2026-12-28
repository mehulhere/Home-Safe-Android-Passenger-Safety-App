export type AlertMessageInput = {
  passengerName: string;
  mapLink?: string;
  destination: string;
  localTime: string;
  trackingLink?: string;
  manual?: boolean;
};

export function earlyWarningMessage(input: AlertMessageInput) {
  return `Home Safe WARNING: ${input.passengerName}'s vehicle remained off the selected route. Latest known location: ${input.mapLink}. Trip destination: ${input.destination}. Time: ${input.localTime}.`;
}

export function emergencyMessage(input: AlertMessageInput) {
  const tracking = input.trackingLink ? ` Live trip and evidence: ${input.trackingLink}.` : "";
  const reason = input.manual
    ? `${input.passengerName} requested help during a protected trip.`
    : `Home Safe could not confirm a stop after the off-route alarm for ${input.passengerName}.`;
  return `Home Safe EMERGENCY: ${reason} Please check on them and call emergency services if needed. Latest known location: ${input.mapLink ?? "unavailable"}. Trip destination: ${input.destination}.${tracking} Time: ${input.localTime}.`;
}
