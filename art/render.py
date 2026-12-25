# -*- coding: utf-8 -*-
"""渲染 TVBox 的位图美术资源（曜石金主题）。

    py -3 art/render.py

依赖：Python 3 + Pillow、本机 Chrome / Edge（无头截图）。

做法：把 art/app_icon.svg、art/banner.svg 以及脚本内的 24 栅格图标铺成一张透明底的
精灵图，用无头浏览器截出来，再用 Pillow 切块、缩放到各个密度目录。
改了 SVG 源文件后重新运行即可，不需要手工导图。
"""
import io
import os
import shutil
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ART = os.path.join(ROOT, 'art')
RES = os.path.join(ROOT, 'app', 'src', 'main', 'res')

CELL = 512          # 精灵图格子边长
LAUNCHER_DP = 48    # android:icon 的基准尺寸
NOTIFY_DP = 24      # 通知小图标基准尺寸
DENSITY = {         # density -> 缩放倍数
    'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4,
}


def find_browser():
    candidates = [
        os.environ.get('CHROME_PATH', ''),
        r'C:\Program Files\Google\Chrome\Application\chrome.exe',
        r'C:\Program Files (x86)\Google\Chrome\Application\chrome.exe',
        r'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe',
        r'C:\Program Files\Microsoft\Edge\Application\msedge.exe',
    ]
    for c in candidates:
        if c and os.path.isfile(c):
            return c
    sys.exit('找不到 Chrome / Edge，可设置环境变量 CHROME_PATH 指定浏览器路径')


def shot(html, width, height, out_png):
    """无头浏览器把 html 截成透明底 PNG。"""
    browser = find_browser()
    tmp = tempfile.mkdtemp(prefix='tvbox-art-')
    page = os.path.join(tmp, 'sheet.html')
    with io.open(page, 'w', encoding='utf-8') as f:
        f.write(html)
    cmd = [browser, '--headless=new', '--disable-gpu', '--hide-scrollbars',
           '--force-device-scale-factor=1', '--default-background-color=00000000',
           '--window-size=%d,%d' % (width, height), '--user-data-dir=' + os.path.join(tmp, 'profile'),
           '--screenshot=' + out_png, 'file:///' + page.replace('\\', '/')]
    subprocess.check_output(cmd, stderr=subprocess.STDOUT)
    shutil.rmtree(tmp, ignore_errors=True)
    return Image.open(out_png).convert('RGBA')


def read(name):
    with io.open(os.path.join(ART, name), encoding='utf-8') as f:
        return f.read()


def svg(body, view='0 0 24 24'):
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="%s" width="100%%" height="100%%" '
            'fill="none" stroke="#FFFFFF" stroke-width="1.75" stroke-linecap="round" '
            'stroke-linejoin="round">%s</svg>') % (view, body)


# 24 栅格细线图标：白色描边，需要时在布局里用 tint 换色
GLYPHS = {
    # 返回 / 前进（保持原图标的粗细观感）
    'back': '<path d="M15 5.5l-6.5 6.5l6.5 6.5" stroke-width="2"/>',
    'pre': '<path d="M9 5.5l6.5 6.5l-6.5 6.5" stroke-width="2"/>',
    # 播放按钮：外圈留一道缺口
    'play': '<circle cx="12" cy="12" r="9.3" stroke-dasharray="53.2 5.2" transform="rotate(40 12 12)"/>'
            '<path d="M10 8.3v7.4l6.3 -3.7z" stroke-width="1.8"/>',
    'video': '<circle cx="12" cy="12" r="9.2"/>'
             '<path d="M10 8.1v7.8l6.6 -3.9z" fill="#FFFFFF" stroke="none"/>',
    'loading': '<circle cx="12" cy="12" r="9" stroke-width="2.6" stroke-dasharray="40 16.5"/>',
    # 空状态：屏幕外框 + 一道横线
    'empty': '<rect x="3.5" y="5" width="17" height="14" rx="2.5" stroke-opacity=".6"/>'
             '<path d="M8.5 12h7" stroke="#F2B84B"/>',
    # 图片加载占位：与启动图标同构的淡色轮廓
    'placeholder': '<rect x="4.6" y="6.9" width="14.8" height="10.2" rx="1.7" stroke-opacity=".16" stroke-width="1.1"/>'
                   '<path d="M10.3 10.1v3.8l3.3 -1.9z" fill="#FFFFFF" fill-opacity=".16" stroke-opacity=".16" '
                   'stroke-width=".9"/>',
    'vod_play': '<circle cx="12" cy="12" r="10.2" stroke-width="1.5"/>'
                '<path d="M10 8.6v6.8l5.8 -3.4z" fill="#FFFFFF" stroke="none"/>',
    'vod_pause': '<circle cx="12" cy="12" r="10.2" stroke-width="1.5"/>'
                 '<path d="M10 8.6v6.8M14.4 8.6v6.8" stroke-width="1.8"/>',
}
# 直播频道列表两侧的滚动指示箭头，原图是 27 x 29
SCROLL_VIEW = '0 0 27 29'
SCROLL_RIGHT = svg('<path d="M8 8.5l5.5 6l-5.5 6M14 8.5l5.5 6l-5.5 6" stroke-width="2.2"/>', SCROLL_VIEW)
SCROLL_LEFT = svg('<path d="M19 8.5l-5.5 6l5.5 6M13 8.5l-5.5 6l5.5 6" stroke-width="2.2"/>', SCROLL_VIEW)
# 通知栏小图标：纯 alpha 单色，系统会自行染色
NOTIFY = svg('<rect x="3.5" y="5.5" width="17" height="13" rx="2.6" stroke-width="1.9"/>'
             '<path d="M10 8.8v6.4l5.4 -3.2z" fill="#FFFFFF" stroke="#FFFFFF" stroke-width="1.4"/>')


def square(name, body, col, row, size=CELL):
    return dict(name=name, svg=body, x=col * CELL, y=row * CELL, w=size, h=size)


def build_sheet():
    items = [
        square('launcher', read('app_icon.svg'), 0, 0),
        square('notify', NOTIFY, 1, 0),
        square('back', svg(GLYPHS['back']), 2, 0),
        square('pre', svg(GLYPHS['pre']), 3, 0),
        square('play', svg(GLYPHS['play']), 0, 1),
        square('video', svg(GLYPHS['video']), 1, 1),
        square('empty', svg(GLYPHS['empty']), 2, 1),
        square('placeholder', svg(GLYPHS['placeholder']), 3, 1),
        square('loading', svg(GLYPHS['loading']), 0, 2),
        square('vod_play', svg(GLYPHS['vod_play']), 1, 2),
        square('vod_pause', svg(GLYPHS['vod_pause']), 2, 2),
        dict(name='scroll_right', svg=SCROLL_RIGHT, x=3 * CELL, y=2 * CELL, w=270, h=290),
        dict(name='scroll_left', svg=SCROLL_LEFT, x=3 * CELL + 280, y=2 * CELL, w=270, h=290),
    ]
    width, height = 4 * CELL, 3 * CELL
    parts = ['<!doctype html><html><head><meta charset="utf-8"><style>html,body{margin:0;background:transparent}'
             'div{position:absolute}svg{display:block;width:100%;height:100%}</style></head><body>']
    for it in items:
        parts.append('<div style="left:%dpx;top:%dpx;width:%dpx;height:%dpx">%s</div>'
                     % (it['x'], it['y'], it['w'], it['h'], it['svg']))
    parts.append('</body></html>')
    return ''.join(parts), width, height, items


def resize(im, w, h=None):
    h = h or w
    return im.resize((w, h), Image.LANCZOS)


def save(im, rel):
    path = os.path.join(RES, rel)
    d = os.path.dirname(path)
    if not os.path.isdir(d):
        os.makedirs(d)
    im.save(path, 'PNG', optimize=True)
    print('  %s  %dx%d' % (rel, im.width, im.height))


def circle_mask(size):
    """抗锯齿圆形遮罩：先画 4 倍大小再缩小。"""
    m = Image.new('L', (size * 4, size * 4), 0)
    ImageDraw.Draw(m).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
    return resize(m, size)


def main():
    html, w, h, items = build_sheet()
    tmpdir = os.path.join(ROOT, '.temp', 'art')
    if not os.path.isdir(tmpdir):
        os.makedirs(tmpdir)
    sheet = shot(html, w, h, os.path.join(tmpdir, 'sheet.png'))
    cells = {}
    for it in items:
        c = sheet.crop((it['x'], it['y'], it['x'] + it['w'], it['y'] + it['h']))
        cells[it['name']] = c

    launcher = cells['launcher']
    launcher_round = launcher.copy()
    launcher_round.putalpha(ImageChops.multiply(launcher.split()[3], circle_mask(CELL)))

    print('启动图标')
    for density, scale in DENSITY.items():
        px = int(LAUNCHER_DP * scale)
        folder = 'mipmap-%s' % density
        save(resize(launcher, px), os.path.join(folder, 'ic_launcher.png'))
        save(resize(launcher_round, px), os.path.join(folder, 'ic_launcher_round.png'))
    save(resize(launcher, 64), os.path.join('drawable-xhdpi', 'ic_favicon.png'))

    print('通知小图标')
    notify = cells['notify'].split()[3]
    for density, scale in DENSITY.items():
        px = int(NOTIFY_DP * scale)
        im = Image.new('RGBA', (px, px), (255, 255, 255, 0))
        im.putalpha(resize(notify, px))
        save(im, os.path.join('drawable-%s' % density, 'ic_stat_notify.png'))

    print('TV 横幅')
    banner_svg = read('banner.svg').replace('width="320" height="180"', 'width="960" height="540"', 1)
    page = ('<!doctype html><html><head><meta charset="utf-8"><style>html,body{margin:0;background:transparent}'
            'svg{display:block}</style></head><body>%s</body></html>' % banner_svg)
    banner = shot(page, 960, 540, os.path.join(tmpdir, 'banner.png'))
    save(resize(banner, 320, 180), os.path.join('drawable-xhdpi', 'app_banner.png'))

    print('应用内 PNG 图标')
    save(resize(cells['back'], 190), os.path.join('drawable', 'icon_back.png'))
    save(resize(cells['pre'], 190), os.path.join('drawable', 'icon_pre.png'))
    save(resize(cells['play'], 190), os.path.join('drawable', 'icon_play.png'))
    save(resize(cells['video'], 200), os.path.join('drawable', 'icon_video.png'))
    save(resize(cells['empty'], 128), os.path.join('drawable', 'icon_empty.png'))
    save(resize(cells['loading'], 52), os.path.join('drawable', 'icon_loading.png'))
    save(resize(cells['placeholder'], 250), os.path.join('drawable', 'icon_img_placeholder.png'))
    save(resize(cells['scroll_right'], 27, 29), os.path.join('drawable', 'scrollview.png'))
    save(resize(cells['scroll_left'], 27, 29), os.path.join('drawable', 'scrollviewleft.png'))
    save(resize(cells['vod_play'], 42), os.path.join('drawable-xhdpi', 'vod_play.png'))
    save(resize(cells['vod_pause'], 42), os.path.join('drawable-xhdpi', 'vod_pause.png'))


if __name__ == '__main__':
    main()
