package io.openflux.desktop.model

/** Creates the transport's conference from the signed-in Telemost page. */
object YandexTelemost {
    const val SITE = "https://telemost.yandex.ru/"

    /** The conference link without its query, null if [url] is not one. */
    fun clean(url: String): String? = NodeTransports.cleanTelemost(url)

    /** Keep one create request per page, including when the account flow polls again. */
    fun script(name: String): String {
        val requestId = name.takeIf { it.matches(Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) }.orEmpty()
        return """
(() => {
  const out = result => JSON.stringify(result);
  if (location.origin !== 'https://telemost.yandex.ru') return out({state: 'waiting'});
  window.__openfluxTelemostCreate ??= (async () => {
    const requestId = '$requestId' || crypto.randomUUID();
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 20000);
    try {
      const response = await fetch(
        'https://cloud-api.yandex.ru/telemost_front/v2/telemost/conferences?next_gen_media_platform_allowed=true',
        {
          method: 'POST',
          credentials: 'include',
          redirect: 'error',
          headers: {
            'Content-Type': 'application/json',
            'Client-Instance-Id': requestId,
            'Idempotency-Key': requestId,
            'X-Telemost-Client-Version': '211.2.0',
          },
          body: '{}',
          signal: controller.signal,
        },
      );
      if (response.status === 401) return out({state: 'expired'});
      if (!response.ok) return out({state: 'fail', error: 'Телемост (HTTP ' + response.status + ')'});
      const conference = await response.json();
      return out({state: 'done', url: conference.uri});
    } catch (error) {
      return out({state: 'fail', error: 'Не удалось подтвердить создание встречи. Повторите запрос или укажите существующую ссылку.'});
    } finally {
      clearTimeout(timeout);
    }
  })();
  return window.__openfluxTelemostCreate;
})()
    """.trimIndent()
    }
}
