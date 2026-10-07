/*
 * Small progressive enhancements. Every page works without this script.
 */
(function () {
    'use strict';

    // Ask for confirmation before submitting forms that carry data-confirm
    // (e.g. deleting a transaction). The form still posts normally.
    document.addEventListener('submit', function (event) {
        var message = event.target.getAttribute('data-confirm');
        if (message && !window.confirm(message)) {
            event.preventDefault();
        }
    });

    // Show the chosen receipt file name inside the upload drop zone.
    document.addEventListener('change', function (event) {
        var input = event.target;
        if (!input.matches || !input.matches('input[type="file"]')) {
            return;
        }
        var label = input.form && input.form.querySelector('[data-file-name]');
        if (label) {
            label.textContent = input.files && input.files.length ? input.files[0].name : '';
        }
    });

    // Doughnut chart for the dashboard category breakdown. Colors come from
    // the CSS custom properties so the chart follows light/dark mode.
    function cssVar(name) {
        return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    }

    function chartPalette() {
        var colors = [];
        for (var i = 1; i <= 8; i++) {
            colors.push(cssVar('--chart-' + i));
        }
        return colors;
    }

    function initCategoryChart() {
        var canvas = document.getElementById('categoryChart');
        var data = window.categoryBreakdown;
        if (!canvas || !window.Chart || !Array.isArray(data) || data.length === 0) {
            return;
        }
        var palette = chartPalette();
        var chart = new window.Chart(canvas, {
            type: 'doughnut',
            data: {
                labels: data.map(function (entry) { return entry.categoryName; }),
                datasets: [{
                    data: data.map(function (entry) { return entry.percentage; }),
                    backgroundColor: data.map(function (_, i) { return palette[i % palette.length]; }),
                    borderColor: cssVar('--surface'),
                    borderWidth: 3,
                    hoverOffset: 6
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: true,
                cutout: '68%',
                plugins: {
                    legend: { display: false },
                    tooltip: {
                        callbacks: {
                            label: function (context) {
                                return ' ' + context.label + ': ' + context.parsed + '%';
                            }
                        }
                    }
                }
            }
        });

        var scheme = window.matchMedia('(prefers-color-scheme: dark)');
        var onSchemeChange = function () {
            var colors = chartPalette();
            var dataset = chart.data.datasets[0];
            dataset.backgroundColor = data.map(function (_, i) { return colors[i % colors.length]; });
            dataset.borderColor = cssVar('--surface');
            chart.update();
        };
        if (scheme.addEventListener) {
            scheme.addEventListener('change', onSchemeChange);
        } else if (scheme.addListener) {
            scheme.addListener(onSchemeChange);
        }
    }

    document.addEventListener('DOMContentLoaded', initCategoryChart);
})();
