package io.kest.metrics

import io.kest.http.HttpConfig
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse

/**
 * Alert rules for the metrics Kest records, in Prometheus rule-file format. Copy the output into your Prometheus (or Grafana, Mimir, VictoriaMetrics) rule files.
 * The defaults are: a high 5xx ratio, slow requests (p95), the service not being scraped, and requests piling up in flight. Every threshold can be changed.
 */
object ProductionRules {
    fun yaml(service: String = "app", errorRatio: Double = 0.05, p95Seconds: Double = 1.0, inFlight: Int = 200, forDuration: String = "5m"): String = """
groups:
  - name: $service-http
    rules:
      - alert: ${pascal(service)}HighErrorRate
        expr: sum(rate(http_requests_total{status=~"5.."}[5m])) / sum(rate(http_requests_total[5m])) > $errorRatio
        for: $forDuration
        labels: { severity: page }
        annotations: { summary: "More than ${(errorRatio * 100).toInt()}% of requests to $service fail with 5xx" }
      - alert: ${pascal(service)}SlowRequests
        expr: histogram_quantile(0.95, sum by (le) (rate(http_request_duration_seconds_bucket[5m]))) > $p95Seconds
        for: $forDuration
        labels: { severity: ticket }
        annotations: { summary: "p95 latency of $service is above ${p95Seconds}s" }
      - alert: ${pascal(service)}Down
        expr: up{job="$service"} == 0
        for: 2m
        labels: { severity: page }
        annotations: { summary: "$service is not being scraped" }
      - alert: ${pascal(service)}RequestsPilingUp
        expr: max(http_requests_in_flight) > $inFlight
        for: 2m
        labels: { severity: ticket }
        annotations: { summary: "More than $inFlight requests in flight at once on $service" }
""".trimStart()
    private fun pascal(s: String) = s.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar(Char::uppercase) }
}

/**
 * Serves a live page at [path]: requests per second, error rate, p50/p95/p99 latency, requests in flight and a table by route, read from the `/metrics` endpoint every few seconds.
 * It also serves the alert rules at `<path>/alerts.yml`. Needs [useMetrics] on the same server. It is for a quick look, not storage: for history use Prometheus and Grafana.
 */
@JvmOverloads
fun HttpConfig.useMetricsDashboard(path: String = "/_dashboard", metricsPath: String = "/metrics", service: String = "app") {
    val base = "/" + path.trim('/')
    val page = PAGE.replace("{{metrics}}", metricsPath).replace("{{service}}", service.replace("<", "&lt;"))
    mount(HttpMethod.GET, base) { HttpResponse(200, mapOf("content-type" to "text/html; charset=utf-8", "cache-control" to "no-store"), page.toByteArray()) }
    mount(HttpMethod.GET, "$base/alerts.yml") { HttpResponse(200, mapOf("content-type" to "text/yaml; charset=utf-8"), ProductionRules.yaml(service).toByteArray()) }
}

private const val PAGE = """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>{{service}} metrics</title>
<style>:root{color-scheme:light dark}body{font:14px system-ui;margin:2rem auto;max-width:60rem;padding:0 1rem}.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(9rem,1fr));gap:.75rem}
.card{border:1px solid #8885;border-radius:.5rem;padding:.75rem}.card b{display:block;font-size:1.6rem}table{border-collapse:collapse;width:100%;margin-top:1.5rem}td,th{border-bottom:1px solid #8884;padding:.3rem .5rem;text-align:left}.bad{color:#d33}</style>
<h1>{{service}}</h1><div class=cards id=cards></div><table id=routes></table><p id=note></p>
<script>
let prev=null;
function parse(t){const o=[];for(const l of t.split('\n')){if(!l||l[0]=='#')continue;const m=l.match(/^([a-zA-Z_:][\w:]*)(\{(.*)\})?\s+(\S+)$/);if(!m)continue;const lab={};(m[3]||'').replace(/(\w+)="((?:[^"\\]|\\.)*)"/g,(_,k,v)=>lab[k]=v);o.push({n:m[1],l:lab,v:parseFloat(m[4])})}return o}
function sum(s,n,f){return s.filter(x=>x.n==n&&(!f||f(x.l))).reduce((a,x)=>a+x.v,0)}
function quant(s,q){const b={};for(const x of s)if(x.n=='http_request_duration_seconds_bucket')b[x.l.le]=(b[x.l.le]||0)+x.v;const e=Object.entries(b).map(([k,v])=>[k=='+Inf'?Infinity:parseFloat(k),v]).sort((a,b)=>a[0]-b[0]);const tot=e.length?e[e.length-1][1]:0;if(!tot)return null;for(const [le,c] of e)if(c>=q*tot)return le;return null}
async function tick(){try{const t=Date.now()/1e3,s=parse(await (await fetch('{{metrics}}')).text());
 const reqs=sum(s,'http_requests_total'),errs=sum(s,'http_requests_total',l=>/^5/.test(l.status));let rps='…',er='…';
 if(prev){const dt=t-prev.t;rps=((reqs-prev.reqs)/dt).toFixed(1);er=reqs>prev.reqs?(100*(errs-prev.errs)/(reqs-prev.reqs)).toFixed(1)+'%':'0%'}prev={t,reqs,errs};
 const f=x=>x==null?'–':x===Infinity?'>max':(x*1000).toFixed(0)+' ms';
 document.getElementById('cards').innerHTML=[['Requests/s',rps],['5xx rate',er],['p50',f(quant(s,.5))],['p95',f(quant(s,.95))],['p99',f(quant(s,.99))],['In flight',sum(s,'http_requests_in_flight')],['Total',reqs]].map(([k,v])=>'<div class=card>'+k+'<b>'+v+'</b></div>').join('');
 const by={};for(const x of s)if(x.n=='http_requests_total'){const k=x.l.method+' '+x.l.route;(by[k]=by[k]||{n:0,e:0}).n+=x.v;if(/^5/.test(x.l.status))by[k].e+=x.v}
 document.getElementById('routes').innerHTML='<tr><th>Route<th>Requests<th>5xx</tr>'+Object.entries(by).sort((a,b)=>b[1].n-a[1].n).map(([k,v])=>'<tr><td>'+k.replace(/</g,'&lt;')+'<td>'+v.n+'<td class='+(v.e?'bad':'')+'>'+v.e).join('');
 document.getElementById('note').textContent=''}catch(e){document.getElementById('note').textContent='Cannot read {{metrics}}: '+e}}
tick();setInterval(tick,3000);
</script>"""
