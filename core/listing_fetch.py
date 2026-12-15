"""
Get a house listing page and turn it into short text for the AI engine
"""
import json
import re
from urllib.parse import urlparse

from bs4 import BeautifulSoup
from curl_cffi import requests
from fastapi import HTTPException


# sites we accept links from
SUPPORTED_SITES = ["daft.ie", "myhome.ie", "eracork.ie"]

MAX_CHARS = 6000  # keeps the text small enough for the local model

# parts of Daft's listing data the model doesn't need (photos, agent, ads...)
SKIP_KEYS = {"media", "images", "photos", "seller", "branding", "sticker", "stickers",
             "features", "facilities", "description", "nearby", "schools", "platform",
             "analytics", "dfpTargetingValues", "label", "pageBranding"}


def is_supported_link(url):
    link = urlparse(url)
    site = link.netloc.lower().removeprefix("www.")
    return link.scheme in ("http", "https") and site in SUPPORTED_SITES


def fetch_listing_text(url):
    #Download the page and return the listing as text.
    try:
        page = requests.get(url, impersonate="chrome", timeout=15)
    except Exception:
        raise HTTPException(status_code=502, detail="Could not reach Daft")

    if page.status_code == 404:
        raise HTTPException(status_code=404, detail="Listing not found or removed")
    if page.status_code >= 400:
        raise HTTPException(status_code=502, detail=f"Daft returned an error ({page.status_code})")

    return listing_text_from_html(page.text)


def listing_text_from_html(html):
    soup = BeautifulSoup(html, "html.parser")
    try:
        data = json.loads(soup.find("script", id="__NEXT_DATA__").string)
        listing = data["props"]["pageProps"]["listing"]
        text = "\n".join(to_lines(listing))
    except (AttributeError, KeyError, TypeError, ValueError):
        text = visible_text(soup)
    return text[:MAX_CHARS]


def to_lines(data, prefix=""):
    lines = []
    for key, value in data.items():
        if key in SKIP_KEYS or value in (None, ""):
            continue
        if isinstance(value, dict):
            lines += to_lines(value, f"{prefix}{key}.")
        elif not isinstance(value, list):
            lines.append(f"{prefix}{key}: {value}")
    return lines


def visible_text(soup):
    for tag in soup(["script", "style", "nav", "header", "footer", "noscript"]):
        tag.decompose()
    text = (soup.find("main") or soup).get_text("\n", strip=True)
    # drop the other properties shown under the listing
    return re.split(r"similar (?:properties|homes|listings)|you may also like|nearby properties",
                    text, flags=re.I)[0]