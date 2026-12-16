"""Offline discovery catalog. Service targets are not qualified MCP adapters."""
import argparse
import json
import re
import sys

from .history import HistoryError

# Stable IDs derived from the initial names; preserve IDs on future renames.
_GROUPS = (
    ("communication", "Gmail|Outlook|Slack|Microsoft Teams|Discord|Telegram|Zoom|Google Chat|Mattermost|Rocket Chat"),
    ("calendar-and-tasks", "Google Calendar|Microsoft To Do|Todoist|TickTick|Things|Any.do|Remember The Milk|CalDAV|Apple Calendar|Google Tasks"),
    ("work-management", "ClickUp|Asana|Trello|Monday.com|Linear|Jira|Basecamp|Wrike|Smartsheet|Airtable"),
    ("notes-and-documents", "Notion|Obsidian|Evernote|OneNote|Google Docs|Microsoft Word|Confluence|Coda|Joplin|Logseq"),
    ("files-and-storage", "Dropbox|OneDrive|Google Drive|Box|Nextcloud|OpenCloud|Syncthing|Seafile|ownCloud|WebDAV"),
    ("development", "GitHub|GitLab|Bitbucket|Codeberg|Gitea|Forgejo|Sentry|Docker Hub|npm|PyPI"),
    ("design-and-media", "Figma|Canva|Adobe Creative Cloud|Penpot|Miro|Lucidchart|Unsplash|Openverse|YouTube|Spotify"),
    ("search-and-research", "SearXNG|Brave Search|Google Search|Bing|DuckDuckGo|Wikipedia|Wolfram Alpha|Crossref|PubMed|OpenAlex"),
    ("data-and-analytics", "Google Sheets|Microsoft Excel|PostgreSQL|SQLite|MySQL|Supabase|Metabase|Grafana|Google Analytics|Looker Studio"),
    ("automation-and-utilities", "Home Assistant|n8n|Node-RED|Zapier|Make|IFTTT|RSS|OpenStreetMap|OpenWeather|FreshRSS"),
)
_FIRST_PARTY = (
    ("work-management", "Work|Tasks"),
    ("notes-and-documents", "Memos|Notebook"),
    ("files-and-storage", "Drive"),
    ("communication", "Contacts|Notify"),
    ("search-and-research", "Search"),
    ("design-and-media", "Photos"),
    ("automation-and-utilities", "Family|Automations|Relay|Dispatch|Compress"),
    ("development", "GitHub Access"),
)
LIBRARIES = ("third-party", "goreecloud")
VERSION = 1


def _slug(name):
    return re.sub(r"[^a-z0-9]+","-",name.lower()).strip("-")


def _entries():
    for library, groups in (("third-party",_GROUPS),("goreecloud",_FIRST_PARTY)):
        for category,names in groups:
            for short in names.split("|"):
                name = short if library=="third-party" else "GoreeCloud "+short
                yield {"id":library+":"+_slug(short),"library":library,"name":name,
                       "category":category,"icon_key":library+":"+_slug(short),
                       "purpose":"search" if category=="search-and-research" else "general",
                       "hosting":"user-hosted" if library=="goreecloud" else "provider-dependent",
                       "status":"catalog-only","execution_available":False,
                       "connection_required":True,"endpoint":None}


def library_entry(identifier):
    if not isinstance(identifier,str) or len(identifier)>100:
        raise HistoryError("Invalid catalog identifier")
    for row in _entries():
        if row["id"]==identifier:
            return row
    raise HistoryError("Unknown MCP catalog entry")


def browse_library(library, *, query="", category=None, offset=0, limit=25):
    if library not in LIBRARIES:
        raise HistoryError("Invalid MCP library")
    if not isinstance(query,str) or len(query)>128 or (query and not query.isprintable()):
        raise HistoryError("Invalid catalog query")
    if type(offset) is not int or not 0<=offset<=10000 or type(limit) is not int or not 1<=limit<=100:
        raise HistoryError("Invalid catalog page")
    all_rows=[r for r in _entries() if r["library"]==library]
    categories=sorted({r["category"] for r in all_rows})
    if category is not None and category not in categories:
        raise HistoryError("Invalid catalog category")
    words=query.casefold().split()
    rows=[r for r in all_rows if (category is None or r["category"]==category)
          and all(w in (r["name"]+" "+r["id"]+" "+r["category"]).casefold() for w in words)]
    page=rows[offset:offset+limit]
    return {"version":VERSION,"library":library,"catalog_count":len(all_rows),
            "categories":categories,"total":len(rows),"offset":offset,"entries":page,
            "next_offset":offset+limit if offset+limit<len(rows) else None}


def main(argv):
    p=argparse.ArgumentParser(prog="goreecloud_ai mcp-library",
                             description="Browse offline service targets without credentials")
    p.add_argument("--library",choices=LIBRARIES,default="third-party")
    p.add_argument("--query",default="")
    p.add_argument("--category")
    p.add_argument("--offset",type=int,default=0)
    p.add_argument("--limit",type=int,default=25)
    a=p.parse_args(argv)
    try:
        print(json.dumps(browse_library(a.library,query=a.query,category=a.category,offset=a.offset,limit=a.limit),ensure_ascii=True))
        return 0
    except HistoryError as exc:
        print("GoreeCloud AI: "+str(exc),file=sys.stderr)
        return 1
