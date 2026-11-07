update trips
set emergency_number = case country_code when 'IN' then '112' else '911' end
where (country_code = 'IN' and emergency_number <> '112')
   or (country_code = 'US' and emergency_number <> '911');

do $$
begin
  if not exists (select 1 from pg_constraint where conname = 'trips_country_emergency_match') then
    alter table trips
      add constraint trips_country_emergency_match check (
        (country_code = 'IN' and emergency_number = '112') or
        (country_code = 'US' and emergency_number = '911')
      );
  end if;
end $$;
