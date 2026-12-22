"""Check a running local platform before or after a user store is configured."""
import json
import sys
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler
from uuid import uuid4

def check(port):
    seen=set()
    opener=build_opener(ProxyHandler({}))
    for method in ('GET','POST'):
        marker=uuid4().hex
        url=f'http://127.0.0.1:{port}/api/v1/devices'
        request=Request(url,method=method,headers={'X-Trace-Id':marker})
        try:
            with opener.open(request, timeout=5):
                raise AssertionError('Anonymous request succeeded')
        except HTTPError as response:
            with response:
                if response.code!=401 or response.headers.get_content_type()!='application/json':
                    raise AssertionError('Expected HTTP 401 JSON')
                raw=response.read().decode()
                body=json.loads(raw)
                trace=response.headers.get('X-Trace-Id')
                if set(body)!= {'code','message','data','traceId'} or body['code']!=401 or body['data'] is not None:
                    raise AssertionError('Unexpected rejection envelope')
                if not trace or trace in seen or trace!=body['traceId'] or marker in raw:
                    raise AssertionError('Unsafe request trace')
                seen.add(trace)
    print('Platform anonymous GET/POST and independent traces verified')

if __name__=='__main__':
    check(int(sys.argv[1]))
