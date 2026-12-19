import json, re, time, urllib.request

UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

def get(u, ref=""):
    req = urllib.request.Request(u, headers={"User-Agent": UA, "Referer": ref})
    return urllib.request.urlopen(req, timeout=20).read().decode("utf-8", "replace")

out = {"ts": int(time.time())}
try:
    m = re.search(r'data-stream="([^"]+)"', get("https://wbsi.kr/onair_radio.php"))
    if m and m.group(1).startswith("http"):
        out["wbs"] = m.group(1)
except Exception as e:
    print("wbs fail", e)
try:
    t = get("https://sminiplay.imbc.com/aacplay.ashx?agent=webapp&channel=mfm", "https://www.imbc.com/").strip()
    if t.startswith("http"):
        out["mbc"] = t.split()[0]
except Exception as e:
    print("mbc fail", e)
try:
    t = get("https://apis.sbs.co.kr/play-api/1.0/onair/channel/S07?v_type=2&platform=pcweb&protocol=hls&ssl=Y&jwt-token=&rnd=1").strip()
    m = re.search(r'https?:\\?/\\?/[^"\'\s]+\.m3u8[^"\'\s]*', t)
    if t.startswith("http"):
        out["sbs"] = t.split()[0]
    elif m:
        out["sbs"] = m.group(0).replace("\\/", "/")
except Exception as e:
    print("sbs fail", e)
json.dump(out, open("streams.json", "w"), ensure_ascii=False)
print(json.dumps(out, ensure_ascii=False))
