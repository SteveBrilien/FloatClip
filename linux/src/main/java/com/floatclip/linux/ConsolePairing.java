package com.floatclip.linux;

import com.floatclip.share.DirectPairing;
import java.io.*;

/** Human SAS confirmation for the CLI; token material is never printed. */
final class ConsolePairing {
    private ConsolePairing() {}
    static boolean confirm(String code)throws IOException {
        System.out.println();System.out.println("FloatClip pairing code: "+code);
        System.out.print("Confirm the SAME code is shown on the other device [y/N]: ");System.out.flush();
        String answer=new BufferedReader(new InputStreamReader(System.in)).readLine();
        return answer!=null&&(answer.equalsIgnoreCase("y")||answer.equalsIgnoreCase("yes"));
    }
}
