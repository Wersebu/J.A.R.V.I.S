#!/usr/bin/env python3
"""Create PRIME only through the existing authenticated admin API on an isolated test Core."""
import argparse
import getpass
import ipaddress
import json
import os
import urllib.request
from urllib.parse import urlsplit


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url', required=True)
    parser.add_argument('--admin-email', required=True)
    parser.add_argument('--email', required=True)
    args = parser.parse_args()
    uri = urlsplit(args.base_url)
    if uri.username or uri.password or uri.query or uri.fragment or uri.path not in ('', '/'):
        raise ValueError('Supply only a Core origin')
    if uri.scheme != 'https':
        address = ipaddress.ip_address(uri.hostname)
        if uri.scheme != 'http' or not (address.is_loopback or address.is_private):
            raise ValueError('HTTPS required outside direct LAN')
    origin = args.base_url.rstrip('/')
    password = getpass.getpass('Administrator password: ')
    tester_password = getpass.getpass('New PRIME password (16+ characters): ')
    if len(tester_password) < 16 or tester_password != getpass.getpass('Repeat PRIME password: '):
        raise ValueError('Passwords do not match or are too short')
    token = None
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            raise ValueError('Refusing to forward credentials across a redirect; use the final Core origin')
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def post(path, body):
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        for header, variable in [('CF-Access-Client-Id', 'CF_ACCESS_CLIENT_ID'), ('CF-Access-Client-Secret', 'CF_ACCESS_CLIENT_SECRET')]:
            if os.environ.get(variable): headers[header] = os.environ[variable]
        req = urllib.request.Request(origin + path, data=json.dumps(body).encode(), headers=headers)
        with opener.open(req, timeout=30) as response:
            data = response.read()
            return json.loads(data) if data else None
    try:
        session = post('/api/v1/auth/login', {'email': args.admin_email, 'password': password})
        token = session['accessToken']
        if session['user']['role'] != 'ADMIN': raise ValueError('Administrator required')
        result = post('/api/v1/auth/accounts/testers', {'email': args.email, 'password': tester_password, 'displayName': 'PRIME'})
        assert result['role'] == 'AI_TESTER'
        print('PRIME account created in the configured test instance. No credentials were written to disk.')
    finally:
        if token: post('/api/v1/auth/logout', {})


if __name__ == '__main__': main()
