"""Enrich public OSM search rows using the same loopback car graph as routing.

Run after places.py. Never send passenger locations to the batch importer.
"""
import http.client
import json
import math
import sys

def distance_km(a, b):
    lat, lon = map(float, a[3:5])
    city_lat, city_lon = map(float, b[3:5])
    return math.hypot(lat - city_lat, (lon - city_lon) * math.cos(math.radians(lat))) * 111.2

def read_rows(source):
    for line in source:
        yield line.rstrip('\n').split('\t')

def enrich(rows, cities):
    router = http.client.HTTPConnection('127.0.0.1', 5087, timeout=5)
    for row in rows:
        _, name, context, lat, lon, rank, search = row
        kind = context.split(',')[0]
        # Prefer campus names over individual buildings for common initialisms.
        if kind in ('university', 'college', 'hospital'):
            initials = ''.join(word[0] for word in name.lower().split() if word.isalpha())
            if len(initials) >= 3 and initials in search.split():
                search = initials + ' ' + search
        if 'bazar' in search.split():
            search += ' bazaar'
        if 'bazaar' in search.split() and 'bazar' not in search.split():
            search += ' bazar'
        if kind != 'city' and cities:
            city = min(cities, key=lambda c: distance_km(row, c))
            if distance_km(row, city) < 5 and city[1].lower() not in search:
                context = (context + ', near ' + city[1]).lstrip(', ')
                search += ' ' + city[1].lower()
        if 'gurgaon' in search.split() and 'gurugram' not in search.split():
            search += ' gurugram'
        if 'gurugram' in search.split() and 'gurgaon' not in search.split():
            search += ' gurgaon'
        # A campus center can be well inside a pedestrian-only area. Label the
        # nearby road point explicitly. It is not a verified campus entrance.
        if kind in ('university', 'college', 'hospital', 'mall', 'station', 'metro station', 'school'):
            router.request('GET', f'/nearest/v1/driving/{lon},{lat}?number=1&generate_hints=false', headers={'Connection': 'close'})
            response = router.getresponse()
            if response.status != 200:
                raise RuntimeError(f'OSRM nearest failed with status {response.status}')
            point = json.load(response)['waypoints'][0]
            if 50 <= point['distance'] <= 200:
                lon, lat = point['location']
                context += f", road ~{round(point['distance'])} m from center"
        yield [row[0], name, context, lat, lon, rank, search]
    router.close()

if __name__ == '__main__':
    with open(sys.argv[1], encoding='utf-8') as source:
        # Later cities can match earlier places. Keep only cities between passes.
        cities = [r for r in read_rows(source) if r[2].split(',')[0] == 'city']
        source.seek(0)
        for place in enrich(read_rows(source), cities):
            print(*place, sep='\t')
