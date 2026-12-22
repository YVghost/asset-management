"""Create isolated, fictional lifecycle examples through the authenticated AMS API.

Run on the Docker host. Reads existing credentials in memory; never creates users,
prints secrets, enables development seeds, or changes existing demo assets.
Without --apply, performs read-only checks and describes the proposed demo.
"""

import argparse
import datetime
import http.cookiejar
import json
import subprocess
import urllib.error
import urllib.parse
import urllib.request


NAME = "AMS Demo · Histórico y licencias"
MARKER = "DEMO-AMS-V6"
EXPECTED_PROJECT = "igkmo8zs5glkjjigltcr0wje"
EXPECTED_ORIGIN = "https://ams.speedsolutionec.com"


def backend_environment(project):
    ids = subprocess.check_output(
        ["docker", "ps", "-q", "--filter", "label=com.docker.compose.project=" + project,
         "--filter", "label=com.docker.compose.service=backend"], text=True
    ).splitlines()
    if len(ids) != 1:
        raise RuntimeError("Expected exactly one AMS backend")
    container = json.loads(subprocess.check_output(["docker", "inspect", ids[0]], text=True))[0]
    return dict(value.split("=", 1) for value in container["Config"]["Env"])


class Client:
    def __init__(self, origin):
        self.origin = origin
        self.token = None
        self.opener = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar())
        )

    def request(self, path, method="GET", data=None, expected=200):
        if method != "GET" and not self.token:
            self.token = self.request("/auth/csrf")
        headers = {"Origin": self.origin, "User-Agent": "AMS-Lifecycle-Demo/1.0"}
        if data is not None:
            headers["Content-Type"] = "application/json"
        if method != "GET":
            headers[self.token["headerName"]] = self.token["token"]
        request = urllib.request.Request(
            self.origin + "/api/v1" + path, method=method, headers=headers,
            data=json.dumps(data).encode() if data is not None else None,
        )
        try:
            with self.opener.open(request, timeout=30) as response:
                if response.status != expected:
                    raise RuntimeError("Unexpected response for " + method + " " + path)
                payload = response.read()
                return json.loads(payload) if payload else None
        except urllib.error.HTTPError as error:
            # Error bodies can contain private data; report the status only.
            raise RuntimeError("HTTP " + str(error.code) + " for " + method + " " + path) from None

    def login(self, email, password):
        result = self.request("/auth/login", "POST", {"email": email, "password": password})
        self.token = None  # Login invalidates the pre-authentication CSRF token.
        if not result.get("user", {}).get("system_admin"):
            raise RuntimeError("A system administrator is required")

    def pages(self, path):
        rows, page = [], 0
        while True:
            separator = "&" if "?" in path else "?"
            result = self.request(path + separator + "size=100&page=" + str(page))
            rows.extend(result["content"])
            if len(rows) >= result["totalElements"]:
                return rows
            page += 1


def seed(client, apply):
    matches = [row for row in client.pages("/system/organizations?search=" + urllib.parse.quote(NAME))
               if row["name"] == NAME]
    if len(matches) > 1:
        raise RuntimeError("Ambiguous demo organization")
    org = matches[0] if matches else None
    if org and org.get("tax_id") != MARKER:
        raise RuntimeError("Existing organization is not marked as this demo")
    if not apply:
        print(json.dumps({"mode": "read-only", "organization": NAME,
                          "already_exists": bool(org), "examples": 5}, ensure_ascii=False))
        return
    if org is None:
        org = client.request("/system/organizations", "POST", {
            "name": NAME, "legalName": "Demostración AMS: datos completamente ficticios",
            "taxId": MARKER, "active": True,
        }, 201)
    if not org["active"]:
        raise RuntimeError("Demo organization is inactive; will not reactivate it automatically")
    root = "/organizations/" + org["id"]
    categories = client.pages(root + "/categories?activeOnly=true")
    existing = {row["asset_code"]: row for row in client.pages(root + "/assets")}
    examples = [
        ("DEMO-HIST-LAP-01", "DEMO · Laptop renovada", "HARDWARE", "Laptops", "2020-03-15",
         "RETIRED", "Renovación tecnológica: equipo sustituido tras completar su vida útil."),
        ("DEMO-HIST-MON-01", "DEMO · Monitor averiado", "HARDWARE", "Monitores", "2021-08-10",
         "RETIRED", "Panel averiado; reparación superior al costo de reemplazo."),
        ("DEMO-HIST-ACT-01", "DEMO · Equipo disponible", "HARDWARE", "Laptops", "2024-02-05",
         "AVAILABLE", None),
        ("DEMO-PAGO-SUSP-01", "DEMO · Licencia sin uso", "DIGITAL", "Licencias de software", "2024-05-15",
         "PAYMENT_STOPPED", "Cese de pago: licencia duplicada y sin usuarios; ejemplo de cancelación registrada en AMS."),
        ("DEMO-PAGO-ACT-01", "DEMO · Suscripción vigente", "DIGITAL", "Suscripciones SaaS", "2025-01-10",
         "AVAILABLE", None),
    ]
    output = []
    for code, name, kind, category_name, acquired, status, reason in examples:
        if code in existing:
            # Preserve any subsequent edits made by a person; never reset an existing demo.
            output.append({"code": code, "id": existing[code]["id"], "created": False,
                           "status": existing[code]["status"]})
            continue
        selected = [c for c in categories if c["name"] == category_name and c["asset_kind"] == kind]
        if len(selected) != 1:
            raise RuntimeError("Missing or ambiguous demo category: " + category_name)
        payload = {
            "assetCode": code, "name": name, "assetKind": kind, "categoryId": selected[0]["id"],
            "description": "Ejemplo ficticio de AMS. No representa bienes ni contratos reales.",
            "acquisitionDate": acquired, "inServiceDate": acquired, "currency": "USD",
            "acquisitionCost": 600 if kind == "HARDWARE" else 120,
            "invoiceReference": "DEMO-SIN-VALOR-COMERCIAL", "usefulLifeMonths": 48,
            "notes": "Demostración de bajas por categoría y cese de pago de licencias.",
        }
        if kind == "HARDWARE":
            payload["hardware"] = {"brand": "Demostración", "model": "Equipo ficticio",
                                   "serialNumber": code, "physicalCondition": "GOOD"}
        else:
            payload["digital"] = {"product": "Software ficticio", "licenseType": "Suscripción demo",
                                  "contractReference": "DEMO-NO-REAL", "activationDate": acquired,
                                  "expirationDate": (datetime.date.today() + datetime.timedelta(days=365)).isoformat(),
                                  "autoRenew": True, "renewalCost": 120, "seats": 5,
                                  "managementUrl": "https://example.invalid/demo"}
        asset = client.request(root + ("/hardware-assets" if kind == "HARDWARE" else "/digital-assets"),
                               "POST", payload, 201)
        if reason:
            asset = client.request(root + "/assets/" + asset["id"] + "/status", "PATCH",
                                   {"status": status, "reason": reason})
        output.append({"code": code, "id": asset["id"], "created": True, "status": asset["status"]})
    print(json.dumps({"organization": NAME, "organization_id": org["id"], "examples": output}, ensure_ascii=False))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    parser.add_argument("--expected-origin", required=True)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    if args.project != EXPECTED_PROJECT or args.expected_origin != EXPECTED_ORIGIN:
        parser.error("Project and origin must identify the authorized AMS deployment")
    env = backend_environment(args.project)
    if env.get("PUBLIC_APP_URL", "").rstrip("/") != args.expected_origin:
        raise RuntimeError("Backend origin does not match the requested destination")
    if env.get("SPRING_PROFILES_ACTIVE") != "prod":
        raise RuntimeError("Expected the production profile")
    client = Client(args.expected_origin)
    logged_in = False
    try:
        client.login(env["MASTER_EMAIL"], env["MASTER_PASSWORD"])
        logged_in = True
        seed(client, args.apply)
    finally:
        if logged_in:
            client.request("/auth/logout", "POST", expected=204)


if __name__ == "__main__":
    main()
