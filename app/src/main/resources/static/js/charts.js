// canvas[data-chart] 를 찾아 그래프를 그린다. 데이터는 서버가 JSON 으로 넣어 준다.
//   line: {labels, values} (최근 24시간, 라벨은 HH:mm)   series: {labels, series: [{label, values}]}
//   ping: {labels, values} (시간별 평균 응답 속도 ms)     bars: {labels, values, times} (일별 최고 접속자와 그 시각)
//   rank: {labels, values, players} (날짜별 순위와 그날 최고 접속자, 1위가 위)
(function () {
  'use strict';

  // 색은 site.css 의 :root 변수에서 읽는다 (사이트 색을 바꾸면 그래프도 같이 바뀜)
  var css = getComputedStyle(document.documentElement);
  function v(name, fallback) {
    var x = css.getPropertyValue(name).trim();
    return x || fallback;
  }
  var C = {
    text: v('--text', '#191919'),
    muted: v('--muted', '#666666'),
    grid: v('--grid', '#ececec'),
    surface: v('--panel', '#ffffff'),
    line: v('--line', '#d9d9d9'),
    series: [v('--accent', '#257de0'), v('--accent-2', '#e2621f')],
    wash: v('--accent-soft', 'rgba(37,125,224,0.10)')
  };

  Chart.defaults.font.family = getComputedStyle(document.body).fontFamily; // 그래프 글자도 사이트 글꼴로
  Chart.defaults.font.size = 12;
  Chart.defaults.color = C.muted;
  // 움직임을 줄여 달라고 설정한 사용자에게는 그리기 효과를 끈다
  if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    Chart.defaults.animation = false;
  }

  var num = new Intl.NumberFormat('ko-KR');

  // 마우스 위치의 세로선 (어느 시각을 보고 있는지)
  var crosshair = {
    id: 'crosshair',
    afterDatasetsDraw: function (chart) {
      var active = chart.tooltip && chart.tooltip.getActiveElements();
      if (!active || !active.length) {
        return;
      }
      var x = active[0].element.x;
      var area = chart.chartArea;
      var ctx = chart.ctx;
      ctx.save();
      ctx.strokeStyle = C.muted;
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(Math.round(x) + 0.5, area.top);
      ctx.lineTo(Math.round(x) + 0.5, area.bottom);
      ctx.stroke();
      ctx.restore();
    }
  };

  var tooltip = {
    backgroundColor: C.surface,
    borderColor: C.line,
    borderWidth: 1,
    titleColor: C.muted,
    titleFont: { weight: 'normal' },
    bodyColor: C.text,
    bodyFont: { weight: 'bold' },
    padding: 10,
    cornerRadius: 4,
    caretSize: 0,
    usePointStyle: true, // 범례·툴팁의 표식은 상자 대신 짧은 선
    boxWidth: 14,
    boxHeight: 2,
    callbacks: {
      // 값이 먼저, 이름은 뒤에
      label: function (item) {
        if (item.raw == null) {
          return ' 오프라인';
        }
        var name = item.chart.data.datasets.length > 1 ? '  ' + item.dataset.label : '';
        return ' ' + num.format(item.raw) + '명' + name;
      },
      labelPointStyle: function () {
        return { pointStyle: 'line', rotation: 0 };
      }
    }
  };

  var axes = {
    x: {
      grid: { display: false },
      border: { color: C.grid },
      ticks: { maxRotation: 0, autoSkip: true, autoSkipPadding: 16 } // 기울이지 않고, 겹치면 건너뜀
    },
    y: {
      beginAtZero: true,
      grid: { color: C.grid, lineWidth: 1 },
      border: { display: false },
      ticks: { precision: 0, maxTicksLimit: 5, padding: 8, callback: function (v) { return num.format(v); } }
    }
  };

  // 24시간 그래프의 HH:mm 라벨에서 오늘이 시작되는 자리 (시각이 거꾸로 가는 곳). 없으면 -1
  function todayStart(labels) {
    for (var i = labels.length - 1; i > 0; i--) {
      if (labels[i] < labels[i - 1]) {
        return i;
      }
    }
    return -1;
  }

  // 앞뒤가 모두 비어(오프라인) 선이 이어지지 않는 값은 점으로 보여 준다
  function pointRadius(ctx) {
    var d = ctx.dataset.data;
    var i = ctx.dataIndex;
    if (d.length < 3) {
      return 4; // 기록이 막 쌓이기 시작했을 땐 점으로라도 보이게
    }
    var alone = d[i] != null && (i === 0 || d[i - 1] == null) && (i === d.length - 1 || d[i + 1] == null);
    return alone ? 2.5 : 0;
  }

  // 단위가 "명" 이 아닌 그래프용 툴팁 (응답 속도 ms 등)
  function unitTooltip(unit, nullText) {
    return Object.assign({}, tooltip, {
      callbacks: Object.assign({}, tooltip.callbacks, {
        label: function (item) {
          return item.raw == null ? ' ' + nullText : ' ' + num.format(item.raw) + unit;
        }
      })
    });
  }

  function lineChart(canvas, labels, series, dayStart, baseTip) {
    var multi = series.length > 1;
    baseTip = baseTip || tooltip;
    // 자정을 넘는 24시간 그래프는 어제 시각에 "어제" 를 붙인다 (처음과 끝 시각이 같아 보이므로)
    var tip = dayStart < 0 ? baseTip : Object.assign({}, baseTip, {
      callbacks: Object.assign({}, baseTip.callbacks, {
        title: function (items) {
          if (!items.length) {
            return '';
          }
          return (items[0].dataIndex < dayStart ? '어제 ' : '오늘 ') + items[0].label;
        }
      })
    });
    new Chart(canvas, {
      type: 'line',
      data: {
        labels: labels,
        datasets: series.map(function (s, i) {
          var color = C.series[i % C.series.length];
          return {
            label: s.label,
            data: s.values,
            borderColor: color,
            backgroundColor: color,
            borderWidth: 2,
            borderJoinStyle: 'round',
            borderCapStyle: 'round',
            fill: i === 0 ? { target: 'origin', above: C.wash } : false,
            pointRadius: pointRadius,
            pointHoverRadius: 5,
            pointBorderColor: C.surface,
            pointHoverBorderWidth: 2,
            tension: 0.25,
            spanGaps: false
          };
        })
      },
      options: {
        responsive: true,
        aspectRatio: canvas.parentNode.clientWidth > 900 ? 3.2 : 2.2, // 넓은 카드에서 너무 높아지지 않게
        interaction: { mode: 'index', intersect: false },
        plugins: {
          // 선이 하나면 범례 없이 제목이 설명, 둘 이상이면 선 모양 범례
          legend: multi ? {
            display: true, align: 'start',
            labels: { boxWidth: 16, boxHeight: 2, color: C.text } // 상자 대신 짧은 선 모양
          } : { display: false },
          tooltip: tip
        },
        scales: axes
      },
      plugins: [crosshair]
    });
  }

  // 일별 최고 접속자 막대. 얇은 막대, 위쪽만 4px 둥글게, 기록 없는 날은 빈칸 (0 과 구분)
  function barChart(canvas, data) {
    var times = data.times || [];
    new Chart(canvas, {
      type: 'bar',
      data: {
        labels: data.labels,
        datasets: [{
          label: '최고',
          data: data.values,
          backgroundColor: C.series[0],
          hoverBackgroundColor: C.series[0],
          borderRadius: { topLeft: 4, topRight: 4 },
          borderSkipped: 'start',
          barPercentage: 0.8,
          categoryPercentage: 0.9,
          maxBarThickness: 14,
          minBarLength: 0
        }]
      },
      options: {
        responsive: true,
        aspectRatio: canvas.parentNode.clientWidth > 900 ? 3.6 : 2.4,
        interaction: { mode: 'index', intersect: false },
        plugins: {
          legend: { display: false },
          tooltip: Object.assign({}, tooltip, {
            usePointStyle: false,
            displayColors: false,
            callbacks: {
              label: function (item) {
                if (item.raw == null) {
                  return '기록 없음';
                }
                var at = times[item.dataIndex];
                return '최고 ' + num.format(item.raw) + '명' + (at ? ' (' + at + ')' : '');
              }
            }
          })
        },
        scales: axes
      }
    });
  }

  // 순위 추이. 숫자가 작을수록 좋으므로 y축을 뒤집어 1위가 맨 위. 순위에 없던 날은 끊김
  function rankChart(canvas, data) {
    var players = data.players || [];
    var color = C.series[0];
    new Chart(canvas, {
      type: 'line',
      data: {
        labels: data.labels,
        datasets: [{
          label: '순위',
          data: data.values,
          borderColor: color,
          backgroundColor: color,
          borderWidth: 2,
          borderJoinStyle: 'round',
          borderCapStyle: 'round',
          fill: false,
          pointRadius: pointRadius,
          pointHoverRadius: 5,
          pointBorderColor: C.surface,
          pointHoverBorderWidth: 2,
          tension: 0,
          spanGaps: false
        }]
      },
      options: {
        responsive: true,
        aspectRatio: canvas.parentNode.clientWidth > 900 ? 3.6 : 2.4,
        interaction: { mode: 'index', intersect: false },
        plugins: {
          legend: { display: false },
          // "12월 9일 · 3위 (52명)" 한 줄
          tooltip: Object.assign({}, tooltip, {
            usePointStyle: false,
            displayColors: false,
            callbacks: {
              title: function () {
                return '';
              },
              label: function (item) {
                if (item.raw == null) {
                  return item.label + ' · 순위 없음';
                }
                var p = players[item.dataIndex];
                return item.label + ' · ' + item.raw + '위' + (p != null ? ' (' + num.format(p) + '명)' : '');
              }
            }
          })
        },
        scales: {
          x: axes.x,
          y: {
            reverse: true,
            min: 1,
            grid: axes.y.grid,
            border: axes.y.border,
            ticks: { precision: 0, maxTicksLimit: 5, padding: 8, callback: function (v) { return num.format(v) + '위'; } }
          }
        }
      },
      plugins: [crosshair]
    });
  }

  function draw(canvas) {
    if (canvas.dataset.drawn) {
      return;
    }
    var data;
    try {
      data = JSON.parse(canvas.dataset.chart);
    } catch (e) {
      return;
    }
    canvas.dataset.drawn = '1';
    var type = canvas.dataset.chartType;
    if (type === 'series') {
      lineChart(canvas, data.labels, data.series, -1);
    } else if (type === 'bars') {
      barChart(canvas, data);
    } else if (type === 'rank') {
      rankChart(canvas, data);
    } else if (type === 'ping') {
      lineChart(canvas, data.labels, [{ label: '응답 속도', values: data.values }], -1, unitTooltip('ms', '기록 없음'));
    } else {
      lineChart(canvas, data.labels, [{ label: '접속자', values: data.values }], todayStart(data.labels));
    }
  }

  // 장기 그래프 기간 버튼: 고른 기간만 보이고, 처음 보일 때 그린다 (숨긴 canvas 는 크기가 0 이라)
  document.querySelectorAll('.range-buttons').forEach(function (group) {
    var card = group.closest('.panel');
    group.addEventListener('click', function (e) {
      var btn = e.target.closest('button[data-range]');
      if (!btn || btn.disabled) {
        return;
      }
      group.querySelectorAll('button[data-range]').forEach(function (b) {
        var on = b === btn;
        b.classList.toggle('active', on);
        b.setAttribute('aria-pressed', on ? 'true' : 'false');
      });
      card.querySelectorAll('[data-range-panel]').forEach(function (panel) {
        panel.hidden = panel.dataset.rangePanel !== btn.dataset.range;
        if (!panel.hidden) {
          panel.querySelectorAll('canvas[data-chart]').forEach(draw);
        }
      });
    });
  });

  // 글꼴을 기다리지 않고 바로 그린다 (그동안은 대체 글꼴).
  document.querySelectorAll('canvas[data-chart]').forEach(function (canvas) {
    if (!canvas.closest('[hidden]')) {
      draw(canvas);
    }
  });
  // 나눔고딕코딩을 다 받으면 그래프 글자만 다시 그린다
  if (document.fonts && document.fonts.load) {
    document.fonts.load('1em NanumGothicCoding').then(function () {
      Object.values(Chart.instances).forEach(function (chart) {
        chart.update('none');
      });
    }, function () {});
  }
})();
