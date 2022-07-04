package net.sf.sevenzipjbinding.android.testapp;

import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.navigation.fragment.NavHostFragment;

public class OutputFragment extends Fragment {

    private TextView outputView;

    @Override
    public View onCreateView(
            LayoutInflater inflater, ViewGroup container,
            Bundle savedInstanceState
    ) {
        // Inflate the layout for this fragment
        return inflater.inflate(R.layout.fragment_output, container, false);
    }

    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        outputView = (TextView)view.findViewById(R.id.output);
        outputView.setMovementMethod(new ScrollingMovementMethod());
    }

    public void putMsg(String text) {
        outputView.append(text);

        final int scrollAmount =
                Math.max(outputView.getLayout().getLineBottom(
                        outputView.getLineCount()-1) - outputView.getHeight(),0);

        if (scrollAmount - outputView.getHeight()*0.1 < outputView.getScrollY()) {
            outputView.post(new Runnable() {
                public void run() {
                    outputView.scrollTo(0, scrollAmount +
                            outputView.getLineHeight()/3);
                }});
        }
    }
}