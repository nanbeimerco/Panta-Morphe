// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.graphics.RectF;
import java.util.Map;
import dev.mozkey.bridge.TapCalibration.Profile;

/** Looks at real key rectangles, not fixed screen coordinates. A calibrated
 * boundary supplies only an additional letter to the manual candidate path. */
final class TapGeometry {
    private TapGeometry() {}
    static char neighbor(Profile fit, Map<Character,RectF> keys, RectF r, char hit,
                         float x,float y,float density) {
        RectF q=keys.get('q');
        if(fit==null || q==null || r==null || !r.contains(x,y) || density<=0 ||
                !fit.matches(q.width()/density,q.height()/density))return 0;
        boolean digit=KeyErrors.digit(hit);
        float u=(x-r.left)/r.width(),v=(y-r.top)/r.height();
        float sx=Math.min(u,1-u),sy=Math.min(v,1-v);
        if (digit) {
            // For a digit only the letter immediately below is admissible.
            char below=KeyErrors.TOP.charAt(KeyErrors.NUMBERS.indexOf(hit));
            RectF t=keys.get(below);
            if(t==null || x<t.left || x>=t.right ||
                    Math.abs(t.top-r.bottom)>.18f*r.height())return 0;
            float band=fit.band(hit,below,true,-1);
            return band>0 && 1-v<=band?below:0;
        }
        if(sx>.28f && sy>.25f)return 0;
        // Do not decide a corner in favour of either neighbour.
        boolean vertical=sy<sx;
        if(Math.abs(sx-sy)<.045f)return 0;
        int direction=(vertical?v:u)<.5f?1:-1;
        float distance=vertical?sy:sx;
        char found=0;
        for(char c='a';c<='z';c++){
            if(c==hit)continue;
            RectF t=keys.get(c);
            if(t==null)continue;
            if(vertical) {
                if(x<t.left || x>=t.right ||
                        Math.abs(direction==1?r.top-t.bottom:t.top-r.bottom)>.16f*r.height() ||
                        Math.abs(t.centerX()-x)>.43f*t.width())continue;
            } else {
                if(y<t.top || y>=t.bottom ||
                        Math.abs(direction==1?r.left-t.right:t.left-r.right)>.16f*r.width() ||
                        Math.abs(t.centerY()-r.centerY())>.2f*r.height())continue;
            }
            float band=fit.band(hit,c,vertical,direction);
            if(band<=0 || distance>band)continue;
            if(found!=0)return 0;
            found=c;
        }
        return found;
    }
}
