package com.yamada.embypocket;

/** Empty-state viewport sizing, independent of pixels/density/runtime. */
final class EmptyStateGeometry {
    private EmptyStateGeometry(){}
    static int available(int viewport,int topInset,int bottomInset,int header,int footer){
        long space=(long)Math.max(0,viewport)-Math.max(0,topInset)-Math.max(0,bottomInset)-Math.max(0,header)-Math.max(0,footer);
        return (int)Math.max(0,space);
    }
    static String remainingServer(java.util.List<Server> servers,String remembered){
        if(servers==null||servers.isEmpty())return "";
        for(Server server:servers)if(server!=null&&server.id!=null&&server.id.equals(remembered))return remembered;
        for(Server server:servers)if(server!=null&&server.id!=null&&!server.id.isEmpty())return server.id;
        return "";
    }
}
