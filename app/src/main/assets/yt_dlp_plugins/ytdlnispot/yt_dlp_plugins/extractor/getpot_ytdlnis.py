"""
PO Token provider that asks the YTDLnis app to mint web PO Tokens with its BotGuard WebView.

The app runs a loopback HTTP server only while the option is enabled and passes
its port and key through the YTDLNIS_POT_PORT / YTDLNIS_POT_KEY env variables.
"""
import json
import os

from yt_dlp.extractor.youtube.pot.provider import (
    PoTokenContext,
    PoTokenProvider,
    PoTokenProviderError,
    PoTokenProviderRejectedRequest,
    PoTokenRequest,
    PoTokenResponse,
    register_provider,
)
from yt_dlp.extractor.youtube.pot.utils import WEBPO_CLIENTS, get_webpo_content_binding
from yt_dlp.networking.common import Request
from yt_dlp.networking.exceptions import HTTPError, RequestError


@register_provider
class YtdlnisPTP(PoTokenProvider):
    PROVIDER_VERSION = '1.0.0'
    PROVIDER_NAME = 'ytdlnis-webview'
    BUG_REPORT_LOCATION = 'https://github.com/deniscerri/ytdlnis/issues'

    _SUPPORTED_CLIENTS = WEBPO_CLIENTS
    _SUPPORTED_CONTEXTS = (PoTokenContext.GVS, PoTokenContext.PLAYER, PoTokenContext.SUBS)
    # the app mints through its own WebView/network, yt-dlp's proxy settings can't be applied to it
    _SUPPORTED_EXTERNAL_REQUEST_FEATURES = None

    def is_available(self) -> bool:
        return bool(os.environ.get('YTDLNIS_POT_PORT'))

    def _real_request_pot(self, request: PoTokenRequest) -> PoTokenResponse:
        content_binding, _ = get_webpo_content_binding(request)
        if not content_binding:
            raise PoTokenProviderRejectedRequest('No content binding available for this request')

        url = f'http://127.0.0.1:{os.environ["YTDLNIS_POT_PORT"]}/get_pot'
        payload = json.dumps({
            'key': os.environ.get('YTDLNIS_POT_KEY', ''),
            'content_binding': content_binding,
        }).encode()

        try:
            response = self._request_webpage(
                Request(
                    url, data=payload, headers={'Content-Type': 'application/json'},
                    proxies={'all': None}, extensions={'timeout': 120.0}),
                note=f'Requesting {request.context.value} PO Token for {request.internal_client_name} client from YTDLnis',
            )
            data = json.loads(response.read().decode())
        except HTTPError as e:
            message = e.msg
            try:
                message = json.loads(e.response.read().decode()).get('error') or message
            except Exception:
                pass
            raise PoTokenProviderError(f'YTDLnis could not mint a PO Token: {message}', expected=True) from e
        except RequestError as e:
            raise PoTokenProviderError(f'Could not reach the YTDLnis PO Token server: {e}', expected=True) from e

        po_token = data.get('po_token')
        if not po_token:
            raise PoTokenProviderError('YTDLnis returned an empty PO Token')

        return PoTokenResponse(po_token=po_token, expires_at=data.get('expires_at'))
