package bzh.stackbzh.org.data;

import java.net.InetAddress;

/**
 * Identite de l'instance qui fait une mise a jour des donnees (hote, utilisateur systeme, PID), pour les comptes
 * rendus Discord : sans elle, deux instances lancees par erreur sur le meme jeu de donnees sont indiscernables.
 */
public record Machine(String host, String user, long pid) {

    public static Machine current() {
        return new Machine(hostName(), System.getProperty("user.name", "inconnu"), ProcessHandle.current().pid());
    }

    /** "hote - utilisateur `x` - PID n". */
    public String line() {
        return host + " - utilisateur `" + user + "` - PID " + pid;
    }

    private static String hostName() {
        String name = System.getenv("COMPUTERNAME");
        if (name == null || name.isBlank()) {
            name = System.getenv("HOSTNAME");
        }
        if (name == null || name.isBlank()) {
            try {
                name = InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                name = "hote-inconnu";
            }
        }
        return name;
    }
}
