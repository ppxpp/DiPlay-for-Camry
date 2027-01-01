'use strict';

function installCardLogo(bridge, bitmap, report, schedule, cancel, oneShot = false) {
    if (!bitmap) throw new Error('Card logo bitmap required');
    let stopped = false;
    let timer;
    const hooks = [];
    const originals = [];

    function stop(keepLogo = false) {
        if (stopped) return;
        stopped = true;
        if (timer !== undefined) cancel(timer);
        bridge.perform(function () {
            for (const entry of hooks) {
                if (entry.method.implementation === entry.replacement) entry.method.implementation = null;
            }
            bridge.scheduleOnMainThread(function () {

                for (const entry of originals) {
                    try {
                        if (!keepLogo && entry.logo.equals(entry.view.getForeground())) {
                            entry.view.setForeground(entry.foreground);
                            entry.view.setForegroundGravity(entry.gravity);
                        }
                    } finally {
                        entry.view.$dispose();
                    }
                }
                originals.length = 0;
                report({ state: keepLogo ? 'CARD_LOGO_COMMITTED' : 'CARD_LOGO_STOPPED' });
            });
        });
    }
    bridge.perform(function () {
        if (stopped) return;
        try {
            const scoring = bridge.use('jp.pioneer.ceam.uicontrol.DynamicScoringView');
            const drawable = bridge.use('android.graphics.drawable.BitmapDrawable');
            const image = bridge.use('jp.pioneer.ceam.uicontrol.ImageBase');
            function apply(view) {
                if (stopped || bitmap.isRecycled()) return;
                let matches = false;
                for (let index = 0; index < view.getChildCount(); index++) {
                    const child = view.getChildAt(index);
                    if (image.class.isInstance(child) &&
                        /^day154x154_images_fengyunwgt_scorebg1(?:_813b)?$/.test(
                            String(bridge.cast(child, image).getImagePrefix()))) matches = true;
                }
                if (!matches) return;
                if (originals.some(entry => entry.view.equals(view))) return;
                if (originals.length >= 8) return;
                const logo = drawable.$new(view.getResources(), bitmap);
                originals.push({ view: bridge.retain(view), foreground: view.getForeground(),
                    gravity: view.getForegroundGravity(), logo });
                view.setForegroundGravity(119);
                view.setForeground(logo);

                report({ state: 'CARD_LOGO_APPLIED', count: originals.length });
                if (oneShot) {
                    if (timer !== undefined) cancel(timer);
                    timer = schedule(() => stop(true), 0);
                }
            }
            for (const signature of [['onFinishInflate'], ['setScoreValue', 'float']]) {
                const method = scoring[signature[0]].overload(...signature.slice(1));
                if (method.implementation !== null) throw new Error('Scoring hook already owned');
                const replacement = function (...args) {
                    const result = method.call(this, ...args);
                    try { apply(this); } catch (_) { }
                    return result;
                };
                method.implementation = replacement;
                hooks.push({ method, replacement });
            }
            bridge.choose('jp.pioneer.ceam.uicontrol.DynamicScoringView', {
                onMatch(view) {
                    const retained = bridge.retain(view);
                    bridge.scheduleOnMainThread(function () {
                        try { apply(retained); } finally { retained.$dispose(); }
                    });
                },
                onComplete() { },
            });
            if (!stopped && originals.length === 0) timer = schedule(stop, 15000);
            else if (!oneShot) timer = schedule(stop, 20000);
            report({ state: 'CARD_LOGO_INSTALLED' });
        } catch (error) {
            stop();
            report({ state: 'CARD_LOGO_ERROR', error: String(error).slice(0, 512) });
        }
    });
    return stop;
}

if (typeof module !== 'undefined') module.exports = installCardLogo;
