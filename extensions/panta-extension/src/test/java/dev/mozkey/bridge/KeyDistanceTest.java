// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/** Compare both bounded implementations with an independent full matrix. */
public class KeyDistanceTest {
    private static final int INF=KeyErrors.FAR;
    private static final String[] KEYS=QwertyCorrection.NEIGHBORS;
    private final int[][] matrix=new int[33][33], buf=new int[3][33];

    private int reference(String a,String b,boolean gaps) {
        int n=a.length(), m=b.length();
        if(gaps && (m<n || m-n>3)) return INF;
        for(int j=0;j<=m;j++) matrix[0][j]=j*10;
        for(int i=1;i<=n;i++) {
            matrix[i][0]=gaps ? INF : i*10;
            char x=a.charAt(i-1);
            for(int j=1;j<=m;j++) {
                char y=b.charAt(j-1);
                int substitution=x==y ? 0 : KeyErrors.digit(x) ? KeyErrors.verticalCost(x,y) :
                    KEYS[x-'a'].indexOf(y)>=0 ? 8:INF;
                int value=Math.min(matrix[i][j-1]+10,matrix[i-1][j-1]+substitution);
                if(!gaps) value=Math.min(value,matrix[i-1][j]+(i>1 && x==a.charAt(i-2) ? 7:10));
                if(i>1 && j>1 && a.charAt(i-2)==y && b.charAt(j-2)==x)
                    value=Math.min(value,matrix[i-2][j-2]+7);
                matrix[i][j]=value;
            }
        }
        return matrix[n][m];
    }
    private void check(String a,String b,boolean gaps,int cap) {
        int answer=reference(a,b,gaps);
        int got=gaps?KeyErrors.gaps(a,b,KEYS,cap,buf):JapanesePrediction.distance(a,b,cap,buf,KEYS);
        if(got!=(answer>cap?INF:answer)) fail(a+" -> "+b+" with "+cap+" gaps="+gaps+" got "+got+" expected "+answer);
    }
    @Test public void crossingOneTemporarilyExpensiveRowIsPossible() {
        assertEquals(7,JapanesePrediction.distance("ap","pa",7,buf,KEYS));
        assertEquals(7,KeyErrors.gaps("ap","pa",KEYS,7,buf));
        assertEquals(14,KeyErrors.gaps("apqa","paaq",KEYS,14,buf));
    }
    @Test public void allShortPairsAtMultipleThresholds() {
        List<String> samples=new ArrayList<>();
        samples.add("");
        for(int i=0;i<samples.size();i++) {
            String a=samples.get(i);
            if(a.length()<4) for(char c:"qwa".toCharArray()) samples.add(a+c);
        }
        for (String a:samples) for(String b:samples)
            for(int limit:new int[]{7,8,10,14,16,17,18,20,26,28,32}) {
                check(a,b,false,limit);
                check(a,b,true,limit);
            }
    }
    @Test public void variedLengthsAndNumericRowDoNotReuseStaleCells() {
        Random r=new Random(1923176L);
        for (int k=0;k<16000;k++) {
            StringBuilder word=new StringBuilder();
            for(int n=r.nextInt(33);n>0;n--) word.append((char)('a'+r.nextInt(26)));
            String target=word.toString();
            boolean gap=r.nextBoolean();
            for(int edits=1+r.nextInt(4);edits>0;edits--) {
                int n=word.length();
                if(n==0 || n<32 && r.nextInt(4)==0)
                    word.insert(r.nextInt(n+1),(char)('a'+r.nextInt(26)));
                else {
                    int pos=r.nextInt(n);
                    if(r.nextBoolean()) word.deleteCharAt(pos);
                    else if(gap && r.nextBoolean()) word.setCharAt(pos,(char)('0'+r.nextInt(10)));
                    else word.setCharAt(pos,(char)('a'+r.nextInt(26)));
                }
            }
            check(word.toString(),target,gap,6+r.nextInt(30));
        }
    }
}
