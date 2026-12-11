package com.yamada.embypocket;

import java.util.*;

/** Gregorian month arithmetic, Monday-first, fixed six weeks; API 24 safe. */
final class WatchDates {
    static Calendar month(int year,int month) { Calendar c=new GregorianCalendar(); c.clear(); c.set(year,month-1,1,12,0,0); return c; }
    static List<Calendar> cells(int year,int month) {
        Calendar start=month(year,month); int offset=(start.get(Calendar.DAY_OF_WEEK)+5)%7; start.add(Calendar.DAY_OF_MONTH,-offset);
        List<Calendar> out=new ArrayList<>(); for(int i=0;i<42;i++) { out.add((Calendar)start.clone()); start.add(Calendar.DAY_OF_MONTH,1); } return out;
    }
    static String date(Calendar c) { return String.format(Locale.US,"%04d-%02d-%02d",c.get(Calendar.YEAR),c.get(Calendar.MONTH)+1,c.get(Calendar.DAY_OF_MONTH)); }
}
