-- Public OpenStreetMap gazetteer, loaded separately from the application data.
create table local_places (
  osm_id text primary key,
  display_name text not null,
  context text not null,
  latitude double precision not null check (latitude between -90 and 90),
  longitude double precision not null check (longitude between -180 and 180),
  rank integer not null,
  search_text text not null
);
