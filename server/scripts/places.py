"""Usage: python places.py ncr.osm.pbf > places.tsv (requires osmium 4.4.0).
OSM data © OpenStreetMap contributors, ODbL 1.0. https://www.openstreetmap.org/copyright
"""
import sys, unicodedata as ud
import osmium as osm
from itertools import chain

name_keys = ('name:en','name','name:hi','alt_name','alt_name:en','alt_name:hi','official_name','official_name:en','official_name:hi','short_name','short_name:en','short_name:hi','old_name','loc_name','int_name','brand','ref')
category_keys = ('place','amenity','railway','aeroway','historic','tourism','public_transport','leisure','shop','office','highway','landuse','building')
ranks = dict(city=100, town=98, university=96, station=95, aerodrome=94, monument=93, attraction=92, museum=91, suburb=90, hospital=89, mall=88, bus_station=87, college=86, neighbourhood=84, village=83, locality=81, quarter=80, school=71, park=70, bus_stop=65, platform=60)
aliases = {'gurugram':'gurgaon','gurgaon':'gurugram','connaught place':'cp','indraprastha institute of information technology delhi':'iiitd iiit delhi'}
def clean(s):
    return ' '.join(s.split())
def norm(s):
    return clean(''.join(c if ud.category(c)[0] in 'LMN' else ' ' for c in ud.normalize('NFKC',s).casefold()))
def points(o):
    if o.is_node():
        yield o.location
    elif o.is_way():
        yield from (n.location for n in o.nodes if n.location.valid())
    elif o.is_area() and not o.from_way():
        yield from (n.location for ring in o.outer_rings() for n in ring if n.location.valid())

for o in osm.FileProcessor(sys.argv[1]).with_areas(osm.filter.KeyFilter('name','name:en','name:hi')).with_filter(osm.filter.KeyFilter('name','name:en','name:hi')):
    if o.is_relation() or (o.is_area() and o.from_way()): continue
    t=dict(o.tags)
    name=next((clean(t[k]) for k in name_keys[:3] if t.get(k)), '')
    if not name: continue
    p=list(points(o))
    if not p: continue
    if o.is_way() and not o.is_closed():
        lat,lon=p[len(p)//2].lat,p[len(p)//2].lon
    else:
        latitudes=[loc.lat for loc in p]
        longitudes=[loc.lon for loc in p]
        lat,lon=(min(latitudes)+max(latitudes))/2,(min(longitudes)+max(longitudes))/2
    if not (28.2<=lat<=29 and 76.75<=lon<=77.8): continue
    cat=next((t[k] for k in category_keys if t.get(k) and t[k]!='yes'),'place')
    if t.get('station')=='subway': cat='metro station'
    rank=95 if cat=='metro station' else ranks.get(cat, 25 if 'highway' in t else 45)
    context=', '.join(dict.fromkeys(clean(x) for x in [cat.replace('_',' '), t.get('addr:suburb',''),t.get('addr:city','')] if x and x!=name))
    alias=aliases.get(norm(name),'')
    if 'delhi technological university' in norm(name) or norm(name)=='delhi college of engineering':
        if lat>28.74 and lon<77.2:
            alias='dtu delhi technological university delhi college of engineering rohini bawana'
            context+=', Rohini'
            rank=99
        elif lon>77.29:
            alias='dtu east delhi campus'
            context+=', East Delhi'
    if norm(name)=='sharda university' and lon>77.45 and lat<28.52:
        context+=', Greater Noida'
    search=' '.join(dict.fromkeys(filter(None, (norm(s) for s in chain((t.get(k,'') for k in name_keys), [alias,context,t.get('addr:street',''),t.get('addr:postcode','')])))))
    oid='r'+str(o.orig_id()) if o.is_area() else o.type_str()+str(o.id)
    if search: print(oid,name,context,f'{lat:.7f}',f'{lon:.7f}',rank,search,sep='\t')
