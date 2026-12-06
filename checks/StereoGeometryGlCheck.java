// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.opengl.GLES20;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Independently forward-project known 3D points; read their source UV after the APK's inverse eye warp. */
final class StereoGeometryGlCheck {
    private static final int[] VALUES = {1,128,255,128,255};
    private static final double TAN = Optics.TANGENT_SPAN;
    private static int program, target, samples;
    private static double worst;
    private static final ByteBuffer pixel = ByteBuffer.allocateDirect(4);

    private static String shader(String name) throws Exception {
        Field field = MirrorRenderer.class.getDeclaredField(name);
        field.setAccessible(true);
        return (String)field.get(null);
    }
    private static int uniform(String name) { return GLES20.glGetUniformLocation(program,name); }
    private static void one(String name,float x) { GLES20.glUniform1f(uniform(name),x); }
    private static void two(String name,double x,double y) { GLES20.glUniform2f(uniform(name),(float)x,(float)y); }
    private static void three(String name,double x,double y,double z) {
        GLES20.glUniform3f(uniform(name),(float)x,(float)y,(float)z);
    }

    static void run(float[] transform, FloatBuffer triangle) throws Exception {
        String vertex = shader("VERTEX"), fragment = shader("FRAGMENT");
        GLES20.glDeleteProgram(MirrorRenderer.linkProgram(vertex,fragment,"panel","r","g","b"));
        // Observe UV just before paint samples the phone. Keep the actual optical ray, cylinder and stereo code.
        String probe = fragment.replace("vec3 paint(vec3 ray)", "uniform vec4 probe;\nvec3 paint(vec3 ray)")
                .replace("float cursorDistanceSquared = 1.0;",
                        "if (probe.z>0.) return vec3(.5+(uv-probe.xy)*probe.zw/8.,.75);\nfloat cursorDistanceSquared = 1.0;");
        program = MirrorRenderer.linkProgram(vertex,probe,"panel","r","g","b");
        int[] names = new int[2];
        GLES20.glGenTextures(1,names,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE7);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,names[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,1,1,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,null);
        GLES20.glGenFramebuffers(1,names,1);
        target=names[1];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,target);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,GLES20.GL_TEXTURE_2D,names[0],0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glUseProgram(program);
        GLES20.glUniform1i(uniform("ambientPalette"),2);
        GLES20.glUniform1i(uniform("depthMap"),DepthAlignment.OUTPUT_UNIT);
        one("reliefUnit",StereoGeometry.MAX_RELIEF/127);
        one("tangentSpan",(float)TAN);
        one("stereoEnabled",1);
        two("curveLimit",10,10);
        GLES20.glUniformMatrix3fv(uniform("eyeToAnchor"),1,false,new float[]{1,0,0,0,1,0,0,0,1},0);
        for (int angle : new int[]{0,26,28,90}) for (boolean portrait : new boolean[]{false,true}) {
            int w=portrait?1080:1920, h=portrait?1920:1080;
            // The 28-degree case uses the v0.1.9 first-install layout for both orientations.
            float extent = angle == 28 ? ScreenProjection.extent(50,80,w,h) : (portrait?.4f:.9f);
            float offset = angle == 28 ? ScreenProjection.verticalOffset(-6,-6,w,h) : (portrait?.12f:-.06f);
            ScreenProjection screen = ScreenProjection.fit(extent,w/(float)h,angle);
            DepthAlignment align = new DepthAlignment(w,h);
            ByteBuffer guide = ByteBuffer.allocateDirect(250*80*4).order(ByteOrder.nativeOrder());
            for (int y=0;y<80;y++) for (int x=0;x<250;x++) {
                guide.put((byte)90).put((byte)98).put((byte)104).put((byte)VALUES[x/50]);
            }
            guide.flip();
            align.upload(guide,250,80);
            int[][] settings = {{0,64,50,100},{2,80,100,100},{4,64,50,60},{4,50,50,60},
                    {4,80,50,60},{4,64,0,60},{4,64,100,60},{8,50,0,100},{8,75,100,72},{8,75,50,52}};
            for (int[] s:settings) {
                StereoGeometry geometry = new StereoGeometry(screen,s[0],s[1],s[2],offset);
                float strength=s[3]/100f;
                align.render(transform,triangle,geometry,strength,s[0]==0);
                if (!portrait && angle==0 && s[0]==4 && s[1]==64 && s[2]==50) checkMeters(w/4,h/4);
                checkPoints(geometry,strength,w,h,triangle);
            }
            align.close();
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        GLES20.glDeleteFramebuffers(1,names,1);
        GLES20.glDeleteTextures(1,names,0);
        GLES20.glDeleteProgram(program);
        System.out.println("Geometric source-coordinate checks="+samples+" max axis error in source pixels="+worst);
    }

    private static void checkMeters(int w,int h) {
        int[] texture=new int[1], readTarget=new int[1];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0+DepthAlignment.OUTPUT_UNIT);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D,texture,0);
        GLES20.glGenFramebuffers(1,readTarget,0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,readTarget[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,GLES20.GL_TEXTURE_2D,texture[0],0);
        double[] expected={10.,4.,2.5}, measured=new double[3];
        for (int i=0;i<3;i++) {
            GLES20.glReadPixels((2*i+1)*w/10,h/2,1,1,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixel);
            if (pixel.get(0)!=pixel.get(3)) throw new AssertionError("uniform layer distance must match in both eyes");
            measured[i]=1./(.25+((pixel.get(0)&255)-128)/254.);
            if (Math.abs(measured[i]-expected[i])>.1) throw new AssertionError("unexpected layer distance "+measured[i]);
        }
        System.out.println("Flat virtual layers (metres) near="+measured[2]+" screen="+measured[1]+" far="+measured[0]);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        GLES20.glDeleteFramebuffers(1,readTarget,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private static void checkPoints(StereoGeometry g,float strength,int w,int h,FloatBuffer triangle) {
        ScreenProjection s=g.screen();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,target);
        GLES20.glViewport(0,0,1,1);
        GLES20.glUseProgram(program);
        two("size",s.width(),s.height());
        three("surround",s.halfAngle(),s.inverseRadius(),s.curvedHeight());
        one("screenYOffset",g.yOffset());
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER,0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0,2,GLES20.GL_FLOAT,false,0,triangle);
        for (int i=1;i<=3;i++) GLES20.glDisableVertexAttribArray(i);
        for(int band=0;band<5;band++) for(double v:new double[]{.24,.76}) {
            double u=(band+.5)/5;
            double angle=(u-.5)*2*s.halfAngle();
            double x=s.halfAngle()==0?(u-.5)*s.width()*TAN:Math.sin(angle)/s.inverseRadius();
            double z=s.halfAngle()==0?1:1+(Math.cos(angle)-1)/s.inverseRadius();
            double y=(g.yOffset()+(v-.5)*s.curvedHeight())*TAN;
            double base=g.meters()==0?0:1./g.meters();
            double normalized=(VALUES[band]-1)/254.;
            double span=2*(base==0?.25:base)*strength;
            double inverse=base+Math.max(-base,Math.min(.5,(normalized-1+g.popout()/100.)*span));
            for(int eye=0;eye<2;eye++) for (int yaw:new int[]{0,22}) {
                double half=(eye==0?-1:1)*g.ipdMm()/2000.;
                double roll=Math.toRadians(yaw==0?0:13), turn=Math.toRadians(yaw);
                double ex=half*Math.cos(roll)*Math.cos(turn), ey=half*Math.sin(roll), ez=half*Math.cos(roll)*Math.sin(turn);
                double rayX=(x-ex*inverse)/(z-ez*inverse),rayY=(y-ey*inverse)/(z-ez*inverse);
                for(int i=1;i<=3;i++) GLES20.glVertexAttrib2f(i,(float)(.5+rayX/TAN),(float)(.5+rayY/TAN));
                three("eyeMeters",ex/TAN,ey/TAN,ez);
                three("eyeOrigin",base*ex/TAN,base*ey/TAN,base*ez);
                one("testEye",eye);
                GLES20.glUniform4f(uniform("probe"),(float)u,(float)v,w,h);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,3);
                GLES20.glReadPixels(0,0,1,1,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixel);
                double error=Math.max(Math.abs((pixel.get(0)&255)/255.-.5),Math.abs((pixel.get(1)&255)/255.-.5))*8;
                if ((pixel.get(2)&255)<185 || GLES20.glGetError()!=GLES20.GL_NO_ERROR || error>.65)
                    throw new AssertionError("source UV error="+error+" at "+g+" eye="+eye+" uv="+u+","+v+" yaw="+yaw);
                samples++; worst=Math.max(worst,error);
            }
        }
    }
}
