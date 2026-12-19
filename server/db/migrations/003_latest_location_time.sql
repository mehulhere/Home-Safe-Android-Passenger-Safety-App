alter table trips add column latest_location_at timestamptz;

with latest_events as (
  select distinct on (trip_id)
    trip_id, latitude, longitude, speed_metres_per_second, occurred_at
  from safety_events
  order by trip_id, occurred_at desc, created_at desc, id desc
)
update trips
set latest_latitude = latest_events.latitude,
    latest_longitude = latest_events.longitude,
    latest_speed_metres_per_second = latest_events.speed_metres_per_second,
    latest_location_at = latest_events.occurred_at
from latest_events
where trips.id = latest_events.trip_id;
