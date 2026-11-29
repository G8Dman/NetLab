#!/usr/bin/env python3
"""Pixel textures and model faces for the projector, FE bridge and server rack."""
import json
from pathlib import Path

from generate_cable_textures import png
from generate_fabrication_textures import Canvas, board, metal

ROOT = Path(__file__).resolve().parents[1] / 'src'
FACES = ('north', 'south', 'east', 'west', 'up', 'down')
INK = (17, 25, 31)
RECESS = (31, 44, 52)
CHAMFER = (89, 110, 122)
CYAN = (105, 218, 222)
COPPER = (218, 147, 79)


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + '\n')


def texture(root, name, canvas, category='block'):
    png(root / 'textures' / category / (name + '.png'), 16, 16, canvas.pixels)


def face(name, uv=None):
    return {'texture': '#' + name, **({'uv': uv} if uv else {})}


def cube(start, end, surfaces):
    return {'from': start, 'to': end,
            'faces': {side: face(value) if isinstance(value, str) else value for side, value in surfaces.items()}}


def full_cube(start, end, texture_name):
    return cube(start, end, dict.fromkeys(FACES, texture_name))


def grating(canvas, left, top, right, bottom, step=2):
    canvas.rect(left-1, top-1, right+1, bottom+1, RECESS)
    for y in range(top, bottom+1, step):
        canvas.rect(left, y, right, y, INK)
        if y < bottom:
            canvas.rect(left, y+1, right, y+1, CHAMFER)


def projector(assets):
    top = metal()
    top.rect(2, 3, 13, 12, RECESS)
    top.rect(3, 4, 12, 11, (66, 83, 93))
    top.rect(3, 4, 12, 4, (124, 147, 155))
    top.rect(10, 7, 11, 9, INK)
    top.dot(10, 7, CYAN)
    top.dot(4, 10, CHAMFER)
    top.dot(6, 10, CHAMFER)
    side = metal()
    grating(side, 3, 4, 12, 11, 3)
    rear = metal()
    grating(rear, 4, 4, 11, 11)
    front = metal()
    front.rect(3, 3, 11, 12, INK)
    front.rect(3, 3, 11, 3, CHAMFER)
    front.rect(12, 6, 13, 8, RECESS)
    front.dot(12, 7, CYAN)
    rim = Canvas((17, 24, 31, 255))
    rim.rect(1, 1, 14, 1, (68, 87, 98))
    rim.rect(2, 2, 13, 13, (43, 59, 68))
    rim.rect(3, 3, 12, 12, INK)
    lens = Canvas((15, 20, 26, 255))
    for y in range(16):
        for x in range(16):
            radius = ((x-7.5)**2+(y-7.5)**2)**.5
            if radius > 7.6:
                continue
            if radius > 6.15:
                color = (83, 124, 142)
            elif radius > 5.1:
                color = (25, 43, 62)
            elif radius > 3.65:
                color = (36, 76, 108)
            else:
                color = (39+x*4, 115-y*3, 149+max(0, 5-y)*6)
            lens.dot(x, y, color)
    lens.line([(3, 8), (4, 5), (7, 3), (9, 3)], (106, 217, 221))
    lens.rect(5, 5, 6, 6, (162, 231, 236))
    lens.dot(5, 5, (220, 251, 244))
    lens.line([(9, 11), (11, 10), (12, 8)], (113, 116, 190))
    surfaces = {'front': front, 'side': side, 'rear': rear, 'top': top, 'rim': rim, 'lens': lens}
    for name, art in surfaces.items():
        texture(assets, 'projector_' + name, art)
    textures = {name: 'netlab:block/projector_' + name for name in surfaces}
    body = cube([1,1,1], [15,9,15], {
        'north': face('front', [0,0,16,16]), 'south': face('rear', [0,0,16,16]),
        'east': face('side', [0,0,16,16]), 'west': face('side', [0,0,16,16]),
        'up': 'top', 'down': 'side'})
    elements = [
        body,
        full_cube([4,2.15,.45], [11.6,8.1,1.04], 'rim'),
        cube([4.55,2.7,.02], [11.05,7.55,.47],
             {**dict.fromkeys(FACES,'rim'), 'north': face('lens', [0,0,16,16])}),
        *(full_cube([x,0,z], [x+2,1,z+2], 'rim') for x in (2,12) for z in (2,12))
    ]
    write(assets/'models/block/projector.json', {'textures': {**textures, 'particle':'#side'}, 'elements': elements})


def external_supply(assets):
    front = metal()
    front.rect(2, 3, 13, 12, RECESS)
    grating(front, 4, 5, 11, 9)
    front.rect(2, 2, 13, 2, COPPER)
    front.rect(2, 11, 5, 13, INK)
    front.rect(3, 12, 4, 12, (55, 76, 80))
    rear = metal()
    rear.rect(2, 3, 13, 12, RECESS)
    rear.rect(5, 6, 10, 10, CHAMFER)
    rear.rect(6, 7, 9, 9, INK)
    grating(rear, 3, 4, 12, 4)
    rear.rect(3, 11, 12, 11, COPPER)
    side = metal()
    grating(side, 3, 4, 12, 11)
    for x in (3, 12):
        side.rect(x, 4, x, 11, (122, 83, 58))
    top = metal()
    top.rect(3, 3, 12, 12, RECESS)
    top.rect(4, 4, 11, 11, (77, 93, 102))
    top.line([(8,5), (6,8), (9,8), (7,10)], (243, 187, 95))
    surfaces = {'front': front, 'rear': rear, 'side': side, 'top': top}
    for name, art in surfaces.items():
        texture(assets, 'external_power_' + name, art)
    textures = {name: 'netlabautomation:block/external_power_' + name for name in surfaces}
    write(assets/'models/block/external_power_supply.json', {
        'parent':'minecraft:block/cube',
        'textures': {
            'particle': textures['side'], 'north': textures['front'], 'south': textures['rear'],
            'east': textures['side'], 'west': textures['side'], 'up': textures['top'], 'down': textures['side']
        }
    })


def rack(assets):
    side = Canvas((44, 50, 56, 255))
    side.rect(1, 0, 1, 15, (52, 59, 65))
    side.rect(14, 0, 14, 15, (36, 43, 50))
    side.rect(4, 2, 11, 13, (48, 54, 61))
    for y in (6, 8, 10):
        side.rect(6, y, 9, y, (37, 43, 50))

    inside = Canvas((36, 42, 48, 255))
    inside.rect(2, 0, 2, 15, (43, 49, 55))
    inside.rect(13, 0, 13, 15, (39, 45, 51))

    rail = Canvas((47, 54, 61, 255))
    rail.rect(0, 0, 0, 15, (57, 64, 71))
    rail.rect(2, 0, 2, 15, (38, 44, 50))
    for y in (5, 9, 13):
        rail.dot(1, y, (56, 63, 70))
    rail.rect(0, 14, 1, 14, (95, 82, 66))

    tray = Canvas((45, 51, 57, 255))
    tray.rect(2, 2, 13, 13, (49, 55, 61))
    for y in (4, 7, 10):
        tray.rect(4, y, 11, y, (42, 48, 54))
    for y in (2, 13):
        for x in (2, 13):
            tray.dot(x, y, (58, 64, 70))

    edge = Canvas((49, 55, 61, 255))
    edge.rect(0, 0, 15, 4, (57, 63, 69))
    edge.rect(0, 12, 15, 15, (41, 47, 53))
    art = {'side':side, 'inside':inside, 'rail':rail, 'tray':tray, 'edge':edge}
    for name, canvas in art.items():
        texture(assets, 'rack_' + name, canvas)

    caps = [
        cube([0,y,0], [16,y+1,16], {
            **{side:face('edge',[0,0,16,16]) for side in ('north','south','east','west')},
            'up':'tray', 'down':'tray'
        }) for y in (0,15)
    ]

    def elements(floor, roof):
        # The caps own the corners. Side panels meet the caps and the other
        # half of a joined rack edge to edge, without overlapping faces.
        bottom = 1 if floor else 0
        top = 15 if roof else 16
        rail_uv = [0, 16-top, 3, 16-bottom]
        walls = [
            cube([x,bottom,0], [x+1,top,16], {
                'north':face('rail',rail_uv), 'south':face('rail',rail_uv),
                'east':'inside' if x == 0 else 'side',
                'west':'side' if x == 0 else 'inside'
            }) for x in (0,15)
        ]
        return walls + [cap for cap, present in zip(caps, (floor, roof)) if present]

    model_dir=assets/'models/block'
    base=json.loads((model_dir/'rack.json').read_text())
    base['textures']={'particle':'#side',**{name:'netlab:block/rack_'+name for name in art}}
    base['elements']=elements(True, True)
    write(model_dir/'rack.json',base)
    for name, floor, roof in (('rack_lower', True, False), ('rack_upper', False, True)):
        write(model_dir/(name+'.json'),{'parent':'netlab:block/rack','elements':elements(floor, roof)})


def analyzer_module(assets):
    card=board()
    card.rect(3,4,12,11,(22,45,58))
    card.rect(4,5,11,10,(37,69,77))
    card.line([(4,8),(6,8),(6,6),(8,6),(8,9),(10,9),(10,7),(11,7)],CYAN)
    card.dot(12, 4, COPPER)
    texture(assets,'module_nl_packet_analyzer',card,'item')
    write(assets/'models/item/module_nl_packet_analyzer.json', {
        'parent':'minecraft:item/generated',
        'textures':{'layer0':'netlab:item/module_nl_packet_analyzer'},
    })


if __name__ == '__main__':
    core = ROOT/'main/resources/assets/netlab'
    projector(core)
    external_supply(ROOT/'automation/resources/assets/netlabautomation')
    rack(core)
    analyzer_module(core)
